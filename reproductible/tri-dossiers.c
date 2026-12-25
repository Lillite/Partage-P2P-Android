/*
 * Liste des dossiers toujours triée dans l'environnement figé (ticket #332).
 *
 * L'ordre dans lequel le système de fichiers rend les entrées d'un dossier (readdir) n'est pas
 * trié : il dépend du système de fichiers et de la machine (sur ext4, du hachage des noms propre
 * à chaque disque). Deux compilations du même commit sur deux machines donnaient parfois un dex R8
 * différent, et les règles R8 d'une même bibliothèque arrivaient alors dans un autre ordre.
 *
 * Cette bibliothèque, chargée par LD_PRELOAD dans l'image Docker de reproductible/, remplace
 * opendir, fdopendir, readdir, readdir64, readdir_r, readdir64_r, rewinddir, telldir, seekdir et
 * closedir. À l'ouverture, elle lit toutes les entrées avec les vraies fonctions de la libc, puis
 * les rend triées : « . » et « .. » d'abord, comme ext4, puis les autres par nom, octet par octet
 * (comme LC_ALL=C). Le contenu des dossiers ne change pas, seul l'ordre est fixé ; aucune entrée
 * n'est ajoutée ni retirée. rewinddir relit le dossier, comme le demande POSIX. telldir et seekdir
 * travaillent sur la position dans la liste triée.
 *
 * Ne passent pas par elle : les programmes liés statiquement, ceux qui appellent getdents64
 * eux-mêmes (Go), et les fonctions internes de la glibc (nftw, fts, glob sans tri, scandir sans
 * comparaison). Le JDK (donc Gradle, AGP et R8), Python, Rust, CMake, make et ls y passent.
 *
 * Si une lecture échoue (mémoire), le dossier est rendu tel que la libc le donne, sans tri, plutôt
 * que de faire échouer la compilation ; avec TRI_DOSSIERS_JOURNAL=1, chaque repli est écrit sur la
 * sortie d'erreur.
 */
#define _GNU_SOURCE
#include <dirent.h>
#include <dlfcn.h>
#include <errno.h>
#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

_Static_assert(sizeof(struct dirent) == sizeof(struct dirent64), "dirent et dirent64 doivent avoir la même forme");

struct liste {
  DIR *flux;
  struct dirent64 **entrees;
  size_t nombre;
  size_t suivante;
  struct liste *apres;
};

static pthread_mutex_t verrou = PTHREAD_MUTEX_INITIALIZER;
static pthread_once_t une_fois = PTHREAD_ONCE_INIT;
static struct liste *ouvertes;

static DIR *(*vrai_opendir)(const char *);
static DIR *(*vrai_fdopendir)(int);
static struct dirent64 *(*vrai_readdir64)(DIR *);
static int (*vrai_readdir_r)(DIR *, struct dirent *, struct dirent **);
static int (*vrai_readdir64_r)(DIR *, struct dirent64 *, struct dirent64 **);
static int (*vrai_closedir)(DIR *);
static void (*vrai_rewinddir)(DIR *);
static long (*vrai_telldir)(DIR *);
static void (*vrai_seekdir)(DIR *, long);

static void verrouiller(void) { pthread_mutex_lock(&verrou); }
static void deverrouiller(void) { pthread_mutex_unlock(&verrou); }

static void *trouver_vraie(const char *nom) {
  void *f = dlsym(RTLD_NEXT, nom);
  if (!f) {
    fprintf(stderr, "tri-dossiers : fonction %s introuvable dans la libc\n", nom);
    abort();
  }
  return f;
}

static void initialiser(void) {
  vrai_opendir = trouver_vraie("opendir");
  vrai_fdopendir = trouver_vraie("fdopendir");
  vrai_readdir64 = trouver_vraie("readdir64");
  vrai_readdir_r = trouver_vraie("readdir_r");
  vrai_readdir64_r = trouver_vraie("readdir64_r");
  vrai_closedir = trouver_vraie("closedir");
  vrai_rewinddir = trouver_vraie("rewinddir");
  vrai_telldir = trouver_vraie("telldir");
  vrai_seekdir = trouver_vraie("seekdir");
  /* Un fork pendant qu'un autre fil tient le verrou laisserait l'enfant bloqué à jamais. */
  pthread_atfork(verrouiller, deverrouiller, deverrouiller);
}

static void charger(void) { pthread_once(&une_fois, initialiser); }

__attribute__((constructor)) static void au_chargement(void) { charger(); }

static int rang_point(const char *n) {
  if (n[0] == '.' && n[1] == '\0') return 0;
  if (n[0] == '.' && n[1] == '.' && n[2] == '\0') return 1;
  return 2;
}

static int comparer(const void *a, const void *b) {
  const char *x = (*(struct dirent64 *const *)a)->d_name;
  const char *y = (*(struct dirent64 *const *)b)->d_name;
  int rx = rang_point(x), ry = rang_point(y);
  if (rx != ry) return rx - ry;
  return strcmp(x, y);
}

static void liberer(struct liste *l) {
  for (size_t i = 0; i < l->nombre; i++) free(l->entrees[i]);
  free(l->entrees);
  l->entrees = NULL;
  l->nombre = l->suivante = 0;
}

static void journal(const char *quoi) {
  const char *v = getenv("TRI_DOSSIERS_JOURNAL");
  if (v && *v && *v != '0') fprintf(stderr, "tri-dossiers : %s\n", quoi);
}

/* Lit tout le dossier et le trie. Rend 0 si la liste est prête, -1 sinon (lecture sans tri). */
static int remplir(struct liste *l) {
  size_t place = 0;
  struct dirent64 *e;
  int erreur = errno;
  errno = 0;
  while ((e = vrai_readdir64(l->flux)) != NULL) {
    if (l->nombre == place) {
      size_t nouvelle = place ? place * 2 : 64;
      struct dirent64 **t = realloc(l->entrees, nouvelle * sizeof *t);
      if (!t) goto echec;
      l->entrees = t;
      place = nouvelle;
    }
    /* Toujours une struct entière : un programme qui recopie *readdir() lit sizeof(struct dirent). */
    size_t taille = e->d_reclen > sizeof(struct dirent64) ? e->d_reclen : sizeof(struct dirent64);
    struct dirent64 *copie = calloc(1, taille);
    if (!copie) goto echec;
    memcpy(copie, e, e->d_reclen);
    l->entrees[l->nombre++] = copie;
  }
  if (errno != 0) goto echec;
  errno = erreur;
  if (l->nombre > 1) qsort(l->entrees, l->nombre, sizeof *l->entrees, comparer);
  return 0;
echec:
  liberer(l);
  vrai_rewinddir(l->flux);
  journal("lecture impossible, dossier rendu sans tri");
  errno = erreur;
  return -1;
}

static void attacher(struct liste *l) {
  verrouiller();
  l->apres = ouvertes;
  ouvertes = l;
  deverrouiller();
}

static void suivre(DIR *flux) {
  if (!flux) return;
  struct liste *l = calloc(1, sizeof *l);
  if (!l) {
    journal("mémoire insuffisante, dossier rendu sans tri");
    return;
  }
  l->flux = flux;
  if (remplir(l) != 0) {
    free(l);
    return;
  }
  attacher(l);
}

static struct liste *trouver(DIR *flux) {
  verrouiller();
  struct liste *l = ouvertes;
  while (l && l->flux != flux) l = l->apres;
  deverrouiller();
  return l;
}

/* Retire le flux de la liste suivie et rend sa liste (ou NULL s'il n'était pas suivi). */
static struct liste *detacher(DIR *flux) {
  verrouiller();
  struct liste **p = &ouvertes;
  while (*p && (*p)->flux != flux) p = &(*p)->apres;
  struct liste *l = *p;
  if (l) *p = l->apres;
  deverrouiller();
  return l;
}

/* Entrée suivante d'un flux suivi, ou NULL à la fin. Deux fils sur le même flux ne reçoivent
 * jamais la même entrée. */
static struct dirent64 *suivante(struct liste *l) {
  size_t i = __atomic_fetch_add(&l->suivante, 1, __ATOMIC_RELAXED);
  return i < l->nombre ? l->entrees[i] : NULL;
}

DIR *opendir(const char *nom) {
  charger();
  DIR *flux = vrai_opendir(nom);
  suivre(flux);
  return flux;
}

DIR *fdopendir(int fd) {
  charger();
  DIR *flux = vrai_fdopendir(fd);
  suivre(flux);
  return flux;
}

struct dirent64 *readdir64(DIR *flux) {
  charger();
  struct liste *l = trouver(flux);
  if (!l) return vrai_readdir64(flux);
  return suivante(l);
}

/* Sur Linux 64 bits, struct dirent et struct dirent64 ont la même forme. */
struct dirent *readdir(DIR *flux) {
  return (struct dirent *)readdir64(flux);
}

/* Copie l'entrée suivante d'un flux suivi dans le tampon de l'appelant (readdir_r, readdir64_r). */
static int lire_dans(struct liste *l, struct dirent64 *tampon, struct dirent64 **resultat) {
  struct dirent64 *e = suivante(l);
  if (!e) {
    *resultat = NULL;
    return 0;
  }
  memcpy(tampon, e, e->d_reclen < sizeof *tampon ? e->d_reclen : sizeof *tampon);
  *resultat = tampon;
  return 0;
}

int readdir64_r(DIR *flux, struct dirent64 *tampon, struct dirent64 **resultat) {
  charger();
  struct liste *l = trouver(flux);
  if (!l) return vrai_readdir64_r(flux, tampon, resultat);
  return lire_dans(l, tampon, resultat);
}

int readdir_r(DIR *flux, struct dirent *tampon, struct dirent **resultat) {
  charger();
  struct liste *l = trouver(flux);
  if (!l) return vrai_readdir_r(flux, tampon, resultat);
  return lire_dans(l, (struct dirent64 *)tampon, (struct dirent64 **)resultat);
}

void rewinddir(DIR *flux) {
  charger();
  struct liste *l = detacher(flux);
  vrai_rewinddir(flux);
  if (!l) return;
  /* POSIX : après rewinddir, le flux montre l'état actuel du dossier. On le relit donc. */
  liberer(l);
  if (remplir(l) != 0) {
    free(l);
    return;
  }
  attacher(l);
}

long telldir(DIR *flux) {
  charger();
  struct liste *l = trouver(flux);
  if (!l) return vrai_telldir(flux);
  size_t i = __atomic_load_n(&l->suivante, __ATOMIC_RELAXED);
  return (long)(i < l->nombre ? i : l->nombre);
}

void seekdir(DIR *flux, long position) {
  charger();
  struct liste *l = trouver(flux);
  if (!l) {
    vrai_seekdir(flux, position);
    return;
  }
  size_t i = position < 0 ? 0 : (size_t)position;
  __atomic_store_n(&l->suivante, i < l->nombre ? i : l->nombre, __ATOMIC_RELAXED);
}

int closedir(DIR *flux) {
  charger();
  struct liste *l = detacher(flux);
  if (l) {
    liberer(l);
    free(l);
  }
  return vrai_closedir(flux);
}
