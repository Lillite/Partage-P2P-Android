/*
 * Copyright 2026 The Partage P2P authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

// Native tests of the RAR driver, run on Linux by the CI against the official UnRAR source.
// Archives: libarchive's test suite (see archives/NOTICE.txt). Passwords as documented there.
#include "../partage_unrar.hpp"

#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fcntl.h>
#include <fstream>
#include <functional>
#include <sstream>
#include <string>
#include <sys/stat.h>
#include <unistd.h>
#include <vector>

using namespace partage;

static int failures = 0;
static int checks = 0;
static std::string dir;

#define CHECK(cond, what)                                                                   \
    do {                                                                                    \
        checks++;                                                                           \
        if (!(cond)) {                                                                      \
            failures++;                                                                     \
            std::fprintf(stderr, "ÉCHEC %s:%d : %s (%s)\n", __FILE__, __LINE__, what, #cond); \
        }                                                                                   \
    } while (0)

struct Recorded {
    Entry entry;
    int code = -100;
    std::string data;
};

class TestSink : public Sink {
public:
    std::vector<Recorded> entries;
    int64_t limit = 1 << 30;
    int abortAt = -1;
    bool dictionaryAllowed = true;

    int begin(const Entry& e) override {
        Recorded r;
        r.entry = e;
        entries.push_back(r);
        if (abortAt >= 0 && static_cast<int>(entries.size()) - 1 == abortAt) return ABORT;
        if (e.flags & (FLAG_DIR | FLAG_LINK)) return SKIP;
        char path[] = "/tmp/partage-unrar-XXXXXX";
        fd_ = mkstemp(path);
        path_ = path;
        return fd_;
    }
    int64_t budget() override { return limit; }
    bool progress(uint64_t) override { return true; }
    void finished(const Entry&, int code) override {
        entries.back().code = code;
        if (fd_ >= 0) {
            ::close(fd_);
            std::ifstream in(path_, std::ios::binary);
            std::stringstream s;
            s << in.rdbuf();
            entries.back().data = s.str();
            ::unlink(path_.c_str());
            fd_ = -1;
        }
    }
    bool allowDictionary(uint64_t) override { return dictionaryAllowed; }

    const Recorded* find(const std::string& name) const {
        for (auto& r : entries)
            if (r.entry.name == name) return &r;
        return nullptr;
    }

private:
    int fd_ = -1;
    std::string path_;
};

static Summary run(const std::string& file, const char* password, TestSink& sink) {
    std::u16string pw;
    if (password != nullptr)
        for (const char* p = password; *p; p++) pw.push_back(static_cast<char16_t>(*p));
    std::string path = file[0] == '/' ? file : dir + "/" + file;
    return extract(path.c_str(), password ? pw.data() : nullptr, pw.size(), sink);
}

static std::string copyTo(const std::string& folder, const std::string& name, size_t keep = SIZE_MAX) {
    std::ifstream in(dir + "/" + name, std::ios::binary);
    std::string data((std::istreambuf_iterator<char>(in)), std::istreambuf_iterator<char>());
    if (keep < data.size()) data.resize(keep);
    std::string out = folder + "/" + name;
    std::ofstream(out, std::ios::binary) << data;
    return out;
}

static void plainRar4() {
    TestSink s;
    Summary r = run("rar.rar", nullptr, s);
    CHECK(r.result == OK, "RAR4 simple : extrait");
    const Recorded* t = s.find("test.txt");
    CHECK(t != nullptr && t->data == "test text document\r\n", "RAR4 simple : contenu de test.txt");
    const Recorded* link = s.find("testlink");
    CHECK(link != nullptr && (link->entry.flags & FLAG_LINK) && link->data.empty(), "RAR4 : le lien n'est jamais suivi");
    const Recorded* d = s.find("testdir");
    CHECK(d != nullptr && (d->entry.flags & FLAG_DIR), "RAR4 : dossier annoncé comme dossier");
    CHECK(s.find("testdir/test.txt") != nullptr, "RAR4 : nom avec dossier gardé tel quel (l'appli le contrôle)");
}

static void storedRar5() {
    TestSink s;
    Summary r = run("rar5_stored.rar", nullptr, s);
    CHECK(r.result == OK && r.files >= 1, "RAR5 stocké : extrait");
}

static void encryptedData() {
    {
        TestSink s;
        CHECK(run("rar_encryption_data.rar", nullptr, s).result == NEEDS_PASSWORD, "données chiffrées sans mot de passe : demandé");
    }
    {
        TestSink s;
        Summary r = run("rar_encryption_data.rar", "password", s);
        CHECK(r.result == OK && r.files > 0, "données chiffrées, bon mot de passe : extrait");
    }
    {
        TestSink s;
        int code = run("rar_encryption_data.rar", "mauvais", s).result;
        CHECK(code == BAD_PASSWORD || code == BAD_DATA_OR_PASSWORD, "données chiffrées, mauvais mot de passe : refusé");
        for (auto& e : s.entries) CHECK(e.code != OK || !(e.entry.flags & FLAG_ENCRYPTED), "aucun fichier chiffré accepté avec un mauvais mot de passe");
    }
}

static void encryptedHeaders() {
    {
        TestSink s;
        CHECK(run("rar_encryption_header.rar", nullptr, s).result == NEEDS_PASSWORD, "noms chiffrés (RAR4) sans mot de passe : demandé");
        CHECK(s.entries.empty(), "noms chiffrés : rien n'est annoncé sans mot de passe");
    }
    {
        TestSink s;
        CHECK(run("rar_encryption_header.rar", "password", s).result == OK, "noms chiffrés (RAR4), bon mot de passe : extrait");
    }
    {
        TestSink s;
        int code = run("rar_encryption_header.rar", "mauvais", s).result;
        CHECK(code != OK, "noms chiffrés (RAR4), mauvais mot de passe : refusé");
    }
    {
        TestSink s;
        CHECK(run("rar5_encrypted_filenames.rar", nullptr, s).result == NEEDS_PASSWORD, "noms chiffrés (RAR5) sans mot de passe : demandé");
    }
    {
        TestSink s;
        CHECK(run("rar5_encrypted_filenames.rar", "password", s).result == OK, "noms chiffrés (RAR5), bon mot de passe : extrait");
    }
    {
        TestSink s;
        CHECK(run("rar5_encrypted_filenames.rar", "mauvais", s).result == BAD_PASSWORD, "noms chiffrés (RAR5), mauvais mot de passe : dit tel quel");
    }
}

static void encryptedRar5() {
    {
        TestSink s;
        CHECK(run("rar5_encrypted.rar", nullptr, s).result == NEEDS_PASSWORD, "RAR5 chiffré sans mot de passe : demandé");
    }
    {
        TestSink s;
        CHECK(run("rar5_encrypted.rar", "password", s).result == OK, "RAR5 chiffré, bon mot de passe : extrait");
    }
    {
        TestSink s;
        CHECK(run("rar5_encrypted.rar", "mauvais", s).result == BAD_PASSWORD, "RAR5 chiffré, mauvais mot de passe : dit tel quel");
    }
}

static void partlyEncrypted() {
    TestSink s;
    Summary r = run("rar_encryption_partially.rar", nullptr, s);
    CHECK(r.result == NEEDS_PASSWORD, "archive en partie chiffrée : mot de passe demandé au premier fichier chiffré");
    CHECK(!s.entries.empty() && s.entries.front().code == OK, "archive en partie chiffrée : les fichiers en clair avant sont extraits");
}

static void volumes() {
    {
        TestSink s;
        Summary r = run("rar5_multiarchive.part01.rar", nullptr, s);
        CHECK(r.result == OK && r.files > 0, "RAR5 en 8 parties : extrait");
    }
    {
        TestSink s;
        Summary r = run("rar_multivolume.part0001.rar", nullptr, s);
        CHECK(r.result == OK && r.files > 0, "RAR4 en 4 parties : extrait");
    }
    {
        char tmpl[] = "/tmp/partage-volumes-XXXXXX";
        std::string folder = mkdtemp(tmpl);
        std::string first = copyTo(folder, "rar5_multiarchive.part01.rar");
        copyTo(folder, "rar5_multiarchive.part02.rar");
        TestSink s;
        Summary r = run(first, nullptr, s);
        CHECK(r.result == MISSING_VOLUME, "partie manquante : dit tel quel");
        std::string cleanup = "rm -rf '" + folder + "'";
        CHECK(std::system(cleanup.c_str()) == 0, "nettoyage");
    }
}

static void links() {
    TestSink s;
    Summary r = run("rar5_symlink.rar", nullptr, s);
    CHECK(r.result == OK, "RAR5 avec liens : extrait");
    int linksSeen = 0;
    for (auto& e : s.entries)
        if (e.entry.flags & FLAG_LINK) {
            linksSeen++;
            CHECK(e.data.empty(), "un lien n'est jamais écrit");
        }
    CHECK(linksSeen > 0, "RAR5 : les liens sont reconnus");
}

static void limits() {
    {
        TestSink s;
        s.limit = 5;
        CHECK(run("rar.rar", nullptr, s).result == TOO_BIG, "plus d'octets que permis : arrêt");
    }
    {
        TestSink s;
        s.abortAt = 0;
        CHECK(run("rar.rar", nullptr, s).result == CANCELLED, "annulation demandée : arrêt");
    }
}

static void broken() {
    char tmpl[] = "/tmp/partage-casse-XXXXXX";
    std::string folder = mkdtemp(tmpl);
    {
        std::string cut = copyTo(folder, "rar.rar", 120);
        TestSink s;
        CHECK(run(cut, nullptr, s).result != OK, "archive coupée : échec propre");
    }
    {
        std::string junk = folder + "/pas-une-archive.rar";
        std::ofstream(junk, std::ios::binary) << "Ceci n'est pas une archive RAR, juste du texte assez long pour être lu.";
        TestSink s;
        CHECK(run(junk, nullptr, s).result == UNKNOWN_FORMAT, "fichier qui n'est pas une archive : reconnu");
    }
    {
        TestSink s;
        CHECK(run(folder + "/absent.rar", nullptr, s).result != OK, "fichier absent : échec propre");
    }
    std::string cleanup = "rm -rf '" + folder + "'";
    CHECK(std::system(cleanup.c_str()) == 0, "nettoyage");
}

static void text() {
    const char16_t pw[] = {u'é', 0xD83D, 0xDE00, 0xD800, u'a'};
    std::vector<wchar_t> w = fromUtf16(pw, 5);
    CHECK(w.size() == 4 && w[0] == 0xE9 && w[1] == 0x1F600 && w[2] == 0xFFFD && w[3] == 'a', "UTF-16 → UTF-32 (paires et moitiés isolées)");
    const wchar_t name[] = {0xE9, 0x1F600, 0x110000, 0};
    CHECK(toUtf8(name) == "\xC3\xA9\xF0\x9F\x98\x80\xEF\xBF\xBD", "UTF-32 → UTF-8");
}

int main(int argc, char** argv) {
    if (argc < 2) {
        std::fprintf(stderr, "usage : test_unrar <dossier des archives>\n");
        return 2;
    }
    dir = argv[1];
    std::printf("UnRAR %s (interface DLL %d)\n", unrarVersion(), unrarDllVersion());
    plainRar4();
    storedRar5();
    encryptedData();
    encryptedHeaders();
    encryptedRar5();
    partlyEncrypted();
    volumes();
    links();
    limits();
    broken();
    text();
    std::printf("%d contrôles, %d échecs\n", checks, failures);
    return failures == 0 ? 0 : 1;
}
