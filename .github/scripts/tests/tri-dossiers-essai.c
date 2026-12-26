/* Programme d'essai de reproductible/tri-dossiers.c (lancé par test_tri_dossiers.py).
 * Usage : tri-dossiers-essai CAS DOSSIER ; écrit une ligne de résultat, code 0 si tout va bien. */
#define _GNU_SOURCE
#include <dirent.h>
#include <fcntl.h>
#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/wait.h>
#include <unistd.h>

#pragma GCC diagnostic ignored "-Wdeprecated-declarations"

static void lister(DIR *d) {
  struct dirent *e;
  int premier = 1;
  while ((e = readdir(d)) != NULL) {
    printf("%s%s", premier ? "" : " ", e->d_name);
    premier = 0;
  }
  printf("\n");
}

struct part { DIR *d; int vus; };

static void *fil(void *p) {
  struct part *x = p;
  while (readdir(x->d)) x->vus++;
  return NULL;
}

int main(int argc, char **argv) {
  if (argc != 3) return 2;
  const char *cas = argv[1], *dos = argv[2];
  DIR *d;
  if (!strcmp(cas, "liste")) {
    d = opendir(dos); lister(d); closedir(d);
  } else if (!strcmp(cas, "fdopendir")) {
    d = fdopendir(open(dos, O_RDONLY | O_DIRECTORY)); lister(d); closedir(d);
  } else if (!strcmp(cas, "readdir_r")) {
    struct dirent tampon, *r; int n = 0;
    d = opendir(dos);
    while (readdir_r(d, &tampon, &r) == 0 && r) { printf("%s%s", n ? " " : "", r->d_name); n++; }
    printf("\n"); closedir(d);
  } else if (!strcmp(cas, "telldir")) {
    d = opendir(dos);
    readdir(d); long pos = telldir(d);
    struct dirent *a = readdir(d); char nom[256]; snprintf(nom, sizeof nom, "%s", a->d_name);
    readdir(d); seekdir(d, pos);
    printf("%s %s\n", nom, readdir(d)->d_name); closedir(d);
  } else if (!strcmp(cas, "rewinddir")) {
    char chemin[4096];
    d = opendir(dos); int avant = 0; while (readdir(d)) avant++;
    snprintf(chemin, sizeof chemin, "%s/nouveau-apres-ouverture", dos); close(open(chemin, O_CREAT | O_WRONLY, 0644));
    rewinddir(d); int apres = 0; while (readdir(d)) apres++;
    unlink(chemin); printf("%d %d\n", avant, apres); closedir(d);
  } else if (!strcmp(cas, "fils")) {
    d = opendir(dos); struct part a = {d, 0}, b = {d, 0}; pthread_t x, y;
    pthread_create(&x, NULL, fil, &a); pthread_create(&y, NULL, fil, &b);
    pthread_join(x, NULL); pthread_join(y, NULL);
    printf("%d\n", a.vus + b.vus); closedir(d);
  } else if (!strcmp(cas, "fork")) {
    d = opendir(dos);
    pid_t p = fork();
    if (p == 0) { DIR *e = opendir(dos); int n = 0; while (readdir(e)) n++; closedir(e); _exit(n > 0 ? 0 : 1); }
    int st; waitpid(p, &st, 0); closedir(d);
    printf("%s\n", WIFEXITED(st) && WEXITSTATUS(st) == 0 ? "enfant ok" : "enfant en échec");
  } else {
    return 2;
  }
  return 0;
}
