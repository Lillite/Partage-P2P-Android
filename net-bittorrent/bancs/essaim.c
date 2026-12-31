/*
 * Fake BitTorrent swarm of the speed benches (VT-M1, VT-M3), all in one program and one thread: the
 * HTTP tracker, the seeders (127.1.x.y, one address each) and silent peers (127.2.x.y: they never
 * answer a connection). The files hold only zeros, so nothing is read from a disk. Linux only: every
 * address of 127.0.0.0/8 answers without being configured.
 *
 * Built and started by BancVitesse.kt. Options, « name=value »:
 *   pieces=               number of pieces of the torrent
 *   semeurs= muets=       how many peers the tracker gives
 *   debit=                KiB/s of each seeder (0: as fast as possible)
 *   rtt=                  ms before each requested block is sent
 *   attente=              ms before a seeder lets us download
 *   melange=1             speeds x0.2, x1 and x10, one seeder in three each
 *   perte=                blocks out of 1000 that come 200 ms late, as after a lost packet over TCP
 *   mobile=1              speed going from x0.25 to x1.75 every 4 s, connection cut every 6 to 12 s
 * Prints « PRET <port of the tracker> » once listening, and « ENVOYE <KiB> » when stopped: by SIGTERM,
 * or by the end of its standard input, so that it never outlives the test that started it. Only
 * programs of this machine are answered.
 */
#define _GNU_SOURCE
#include <arpa/inet.h>
#include <errno.h>
#include <netinet/in.h>
#include <netinet/tcp.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/epoll.h>
#include <sys/resource.h>
#include <sys/socket.h>
#include <time.h>
#include <unistd.h>

typedef unsigned char u8;
typedef long long i64; /* microseconds */

enum { QUEUE = 4096, MAX_PEERS = 5000, MAX_BLOCK = 1 << 17 };

typedef struct {
    unsigned piece, begin, length; /* length 0: cancelled */
    i64 due;
} Request;

typedef struct {
    int fd, seeder;
    int shaken, interested, unchoked;
    i64 unchokeAt, nextSend, cutAt;
    double rate; /* bytes a second */
    unsigned luck;
    u8 in[MAX_BLOCK];
    int inUsed;
    Request queue[QUEUE];
    unsigned head, tail;
    u8 out[1 << 16];
    int outUsed, outSent;
    unsigned zeros; /* bytes of the block being sent */
} Peer;

static int seederPort, silentPort, pieces, seeders, silents, mixed, lossy, mobile;
static double rate;
static i64 rtt, unchokeDelay, sent, begun;
static u8 infohash[20];
static u8 zeroBytes[MAX_BLOCK];
static Peer *peers[MAX_PEERS];
static int peerCount;
static volatile sig_atomic_t stop;

static i64 now(void) {
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return t.tv_sec * 1000000LL + t.tv_nsec / 1000;
}

static void put32(u8 *p, unsigned v) { p[0] = v >> 24; p[1] = v >> 16; p[2] = v >> 8; p[3] = v; }
static unsigned get32(const u8 *p) { return (unsigned)p[0] << 24 | p[1] << 16 | p[2] << 8 | p[3]; }

/* Each seeder draws its own numbers, the same at every run: two runs must give the same speed. */
static unsigned chance(Peer *p) {
    unsigned x = p->luck ? p->luck : 2463534242u + 2654435761u * p->seeder;
    if (!x) x = 1;
    x ^= x << 13; x ^= x >> 17; x ^= x << 5;
    return p->luck = x;
}

static void add(Peer *p, const void *d, int n) {
    if (p->outUsed + n > (int)sizeof p->out) return;
    memcpy(p->out + p->outUsed, d, n);
    p->outUsed += n;
}

static void greet(Peer *p) {
    u8 h[68] = {19};
    memcpy(h + 1, "BitTorrent protocol", 19);
    h[25] = 0x10; /* extension protocol, for the request queue size below */
    memcpy(h + 28, infohash, 20);
    memcpy(h + 48, "-XX0001-", 8);
    put32(h + 56, chance(p));
    put32(h + 60, chance(p));
    put32(h + 64, p->seeder);
    add(p, h, 68);
    const char *ext = "d1:mde4:reqqi2000ee";
    u8 m[64];
    int n = strlen(ext);
    put32(m, 2 + n);
    m[4] = 20;
    m[5] = 0;
    memcpy(m + 6, ext, n);
    add(p, m, 6 + n);
    static u8 have[5 + 8192];
    int bytes = (pieces + 7) / 8;
    memset(have, 255, sizeof have);
    if (pieces % 8) have[4 + bytes] = 0xff << (8 - pieces % 8);
    put32(have, 1 + bytes);
    have[4] = 5;
    add(p, have, 5 + bytes);
}

/* One whole message of the peer; m[0] is its type. */
static void message(Peer *p, const u8 *m, unsigned n) {
    if (m[0] == 2 && !p->interested) {
        p->interested = 1;
        p->unchokeAt = now() + unchokeDelay;
    } else if (m[0] == 6 && n >= 13 && p->unchoked && p->head - p->tail < QUEUE) {
        Request *r = &p->queue[p->head++ % QUEUE];
        r->piece = get32(m + 1);
        r->begin = get32(m + 5);
        r->length = get32(m + 9);
        if (r->length > MAX_BLOCK) r->length = 0;
        r->due = now() + rtt + (lossy && chance(p) % 1000 < (unsigned)lossy ? 200000 : 0);
    } else if (m[0] == 8 && n >= 13) {
        for (unsigned i = p->tail; i != p->head; i++) {
            Request *r = &p->queue[i % QUEUE];
            if (r->piece == get32(m + 1) && r->begin == get32(m + 5)) r->length = 0;
        }
    }
}

static int parse(Peer *p) {
    int at = 0;
    if (!p->shaken) {
        if (p->inUsed < 68) return 0;
        if (p->in[0] != 19 || memcmp(p->in + 28, infohash, 20)) return -1; /* encrypted, or another torrent */
        greet(p);
        p->shaken = 1;
        at = 68;
    }
    while (p->inUsed - at >= 4) {
        unsigned n = get32(p->in + at);
        if (n > sizeof p->in - 4) return -1;
        if ((unsigned)(p->inUsed - at) < 4 + n) break;
        if (n) message(p, p->in + at + 4, n);
        at += 4 + n;
    }
    memmove(p->in, p->in + at, p->inUsed - at);
    p->inUsed -= at;
    return 0;
}

static double rateNow(const Peer *p, i64 t) {
    if (!mobile) return p->rate;
    double at = (double)((t - begun + p->seeder * 370000LL) % 4000000) / 4000000; /* triangle wave, each its own */
    return p->rate * (0.25 + 1.5 * (at < .5 ? 2 * at : 2 - 2 * at));
}

/* 1: something was sent, 0: nothing to do now, -1: connection lost. */
static int push(Peer *p, const void *d, int n, int more) {
    int r = send(p->fd, d, n, MSG_NOSIGNAL | (more ? MSG_MORE : 0));
    return r >= 0 ? r : errno == EAGAIN ? 0 : -1;
}

static int serve(Peer *p) {
    i64 t = now();
    if (p->cutAt && t >= p->cutAt) return -1;
    if (p->interested && !p->unchoked && t >= p->unchokeAt) {
        const u8 m[5] = {0, 0, 0, 1, 1};
        add(p, m, 5);
        p->unchoked = 1;
    }
    for (int k = 0; k < 64; k++) {
        if (p->outUsed > p->outSent) {
            int r = push(p, p->out + p->outSent, p->outUsed - p->outSent, p->zeros > 0);
            if (r < 0) return -1;
            p->outSent += r;
            if (p->outSent < p->outUsed) return 0;
            p->outUsed = p->outSent = 0;
        }
        if (p->zeros) {
            int r = push(p, zeroBytes, p->zeros, 0);
            if (r < 0) return -1;
            p->zeros -= r;
            sent += r;
            if (p->zeros) return 0;
        }
        while (p->tail != p->head && p->queue[p->tail % QUEUE].length == 0) p->tail++;
        if (p->tail == p->head) return 0;
        const Request *r = &p->queue[p->tail % QUEUE];
        if (r->due > t) return 0;
        if (p->rate > 0) {
            if (p->nextSend > t) return 0;
            if (p->nextSend < t - 20000) p->nextSend = t - 20000;
            p->nextSend += (i64)(r->length * 1e6 / rateNow(p, t));
        }
        u8 m[13];
        put32(m, 9 + r->length);
        m[4] = 7;
        put32(m + 5, r->piece);
        put32(m + 9, r->begin);
        add(p, m, 13);
        p->zeros = r->length;
        p->tail++;
    }
    return 0;
}

/* The port the system chose for [s]. */
static int portOf(int s) {
    struct sockaddr_in a;
    socklen_t n = sizeof a;
    getsockname(s, (void *)&a, &n);
    return ntohs(a.sin_port);
}

static int fromHere(const struct sockaddr_in *a) { return ntohl(a->sin_addr.s_addr) >> 24 == 127; }

static int listening(int backlog, int nonblocking) {
    int s = socket(AF_INET, SOCK_STREAM | (nonblocking ? SOCK_NONBLOCK : 0), 0);
    struct sockaddr_in a = {.sin_family = AF_INET};
    if (bind(s, (void *)&a, sizeof a) || listen(s, backlog)) {
        perror("port");
        exit(1);
    }
    return s;
}

/* Nobody accepts there and the queue is full: connections stay unanswered, as from a dead peer. */
static void silence(void) {
    silentPort = portOf(listening(0, 0));
    for (int i = 0; i < 4; i++) {
        int s = socket(AF_INET, SOCK_STREAM | SOCK_NONBLOCK, 0);
        struct sockaddr_in a = {.sin_family = AF_INET, .sin_port = htons(silentPort), .sin_addr.s_addr = htonl(0x7f000001)};
        if (connect(s, (void *)&a, sizeof a) && errno != EINPROGRESS) perror("muet");
    }
}

static int peerList(u8 *to) {
    int n = 0;
    for (int i = 0; i < seeders + silents; i++) {
        int silent = i >= seeders, k = silent ? i - seeders : i;
        put32(to + n, (silent ? 0x7f020000u : 0x7f010000u) + (k / 250 << 8) + k % 250 + 1);
        to[n + 4] = (silent ? silentPort : seederPort) >> 8;
        to[n + 5] = silent ? silentPort : seederPort;
        n += 6;
    }
    return n;
}

/* Answers one announce: every peer at once, and the torrent asked for becomes the one we seed. */
static void announce(int listener) {
    struct sockaddr_in who;
    socklen_t size1 = sizeof who;
    int s = accept(listener, (void *)&who, &size1);
    if (s < 0) return;
    if (!fromHere(&who)) {
        close(s);
        return;
    }
    struct timeval patience = {0, 200000};
    setsockopt(s, SOL_SOCKET, SO_RCVTIMEO, &patience, sizeof patience);
    char ask[8192];
    int n = 0, r;
    ask[0] = 0;
    while (n < (int)sizeof ask - 1 && !strstr(ask, "\r\n\r\n") && (r = recv(s, ask + n, sizeof ask - 1 - n, 0)) > 0) ask[n += r] = 0;
    const char *h = strstr(ask, "info_hash=");
    if (h) {
        h += 10;
        for (int i = 0; i < 20 && *h; i++) {
            unsigned x = (u8)*h;
            if (*h == '%' && sscanf(h + 1, "%2x", &x) == 1) h += 2;
            h++;
            infohash[i] = x;
        }
    }
    static u8 list[6 * 2 * MAX_PEERS], reply[sizeof list + 256];
    int size = peerList(list);
    char body[64], head[128];
    int b = snprintf(body, sizeof body, "d8:intervali1800e5:peers%d:", size);
    int l = snprintf(head, sizeof head, "HTTP/1.0 200 OK\r\nContent-Length: %d\r\n\r\n", b + size + 1);
    memcpy(reply, head, l);
    memcpy(reply + l, body, b);
    memcpy(reply + l + b, list, size);
    reply[l + b + size] = 'e';
    if (send(s, reply, l + b + size + 1, MSG_NOSIGNAL) < 0) perror("tracker");
    close(s);
}

static void welcome(int listener, int ep) {
    int s, one = 1;
    struct sockaddr_in a;
    socklen_t n = sizeof a;
    while ((s = accept4(listener, (void *)&a, &n, SOCK_NONBLOCK)) >= 0) {
        Peer *p = peerCount < MAX_PEERS && fromHere(&a) ? calloc(1, sizeof *p) : 0;
        if (!p) {
            close(s);
            continue;
        }
        getsockname(s, (void *)&a, &n);
        unsigned ip = ntohl(a.sin_addr.s_addr);
        const double speeds[3] = {.2, 1, 10};
        p->fd = s;
        p->seeder = (ip >> 8 & 255) * 250 + (ip & 255) - 1;
        p->rate = rate * (mixed ? speeds[p->seeder % 3] : 1);
        if (mobile) p->cutAt = now() + 6000000 + chance(p) % 6000000;
        setsockopt(s, IPPROTO_TCP, TCP_NODELAY, &one, sizeof one);
        struct epoll_event e = {.events = EPOLLIN, .data.ptr = p};
        epoll_ctl(ep, EPOLL_CTL_ADD, s, &e);
        peers[peerCount++] = p;
    }
}

static void hear(Peer *p) {
    int r = recv(p->fd, p->in + p->inUsed, sizeof p->in - p->inUsed, 0);
    if (r > 0) p->inUsed += r;
    if (r == 0 || (r < 0 && errno != EAGAIN) || (r > 0 && parse(p) < 0)) {
        close(p->fd);
        p->fd = -1;
    }
}

static double option(int n, char **v, const char *name, double byDefault) {
    size_t l = strlen(name);
    for (int i = 1; i < n; i++)
        if (!strncmp(v[i], name, l) && v[i][l] == '=') return atof(v[i] + l + 1);
    return byDefault;
}

static void onStop(int s) { stop = s; }

int main(int n, char **v) {
    pieces = option(n, v, "pieces", 1);
    seeders = option(n, v, "semeurs", 1);
    silents = option(n, v, "muets", 0);
    rate = option(n, v, "debit", 0) * 1024;
    rtt = option(n, v, "rtt", 0) * 1000;
    unchokeDelay = option(n, v, "attente", 0) * 1000;
    mixed = option(n, v, "melange", 0);
    lossy = option(n, v, "perte", 0);
    mobile = option(n, v, "mobile", 0);
    if (seeders > MAX_PEERS || silents > MAX_PEERS || pieces > 8 * 8192) return 2;
    struct rlimit files;
    getrlimit(RLIMIT_NOFILE, &files);
    files.rlim_cur = files.rlim_max;
    setrlimit(RLIMIT_NOFILE, &files);
    struct sigaction stopping = {.sa_handler = onStop};
    sigaction(SIGTERM, &stopping, 0);
    if (silents) silence();
    int door = listening(4096, 1), tracker = listening(64, 1), parent = STDIN_FILENO, ep = epoll_create1(0);
    struct epoll_event e = {.events = EPOLLIN, .data.ptr = &door}, ev[512];
    epoll_ctl(ep, EPOLL_CTL_ADD, door, &e);
    e.data.ptr = &tracker;
    epoll_ctl(ep, EPOLL_CTL_ADD, tracker, &e);
    e.data.ptr = &parent;
    if (epoll_ctl(ep, EPOLL_CTL_ADD, parent, &e)) stop = 1;
    seederPort = portOf(door);
    begun = now();
    printf("PRET %d\n", portOf(tracker));
    fflush(stdout);
    while (!stop) {
        int got = epoll_wait(ep, ev, 512, peerCount ? 1 : 100);
        for (int i = 0; i < got; i++) {
            if (ev[i].data.ptr == &door) welcome(door, ep);
            else if (ev[i].data.ptr == &tracker) announce(tracker);
            else if (ev[i].data.ptr == &parent) stop = read(parent, &(char){0}, 1) <= 0;
            else hear(ev[i].data.ptr);
        }
        for (int i = 0; i < peerCount; i++) {
            Peer *p = peers[i];
            if (p->fd >= 0 && serve(p) >= 0) continue;
            if (p->fd >= 0) close(p->fd);
            free(p);
            peers[i--] = peers[--peerCount];
        }
    }
    printf("ENVOYE %lld\n", sent >> 10);
    return 0;
}
