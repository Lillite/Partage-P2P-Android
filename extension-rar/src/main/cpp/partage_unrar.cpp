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
#include "partage_unrar.hpp"

#include <cerrno>
#include <cstring>
#include <memory>
#include <unistd.h>

#ifndef _UNIX
#define _UNIX
#endif
#include "dll.hpp"

namespace partage {

namespace {

constexpr uint64_t PROGRESS_STEP = 1u << 20;

struct Context {
    Sink* sink = nullptr;
    std::vector<wchar_t> password;
    bool hasPassword = false;
    bool askedPassword = false;
    bool missingVolume = false;
    bool dictionaryRefused = false;
    int fd = -1;            // where the current entry's bytes go, -1 when skipping
    int64_t remaining = 0;  // bytes the sink still accepts for this entry
    uint64_t total = 0;
    uint64_t reported = 0;
    int fail = OK;          // our own reason to stop, takes precedence over UnRAR's code
};

void wipe(std::vector<wchar_t>& v) {
    volatile wchar_t* p = v.data();
    for (size_t i = 0; i < v.size(); i++) p[i] = 0;
    v.clear();
    v.shrink_to_fit();
}

bool writeAll(int fd, const unsigned char* data, size_t size) {
    while (size > 0) {
        ssize_t n = ::write(fd, data, size);
        if (n < 0) {
            if (errno == EINTR) continue;
            return false;
        }
        data += n;
        size -= static_cast<size_t>(n);
    }
    return true;
}

int CALLBACK onUnrar(UINT msg, LPARAM user, LPARAM p1, LPARAM p2) {
    auto* c = reinterpret_cast<Context*>(user);
    switch (msg) {
        case UCM_NEEDPASSWORDW: {
            c->askedPassword = true;
            if (!c->hasPassword || p2 <= 1) return -1;
            auto* out = reinterpret_cast<wchar_t*>(p1);
            size_t n = c->password.size();
            if (n > static_cast<size_t>(p2) - 1) n = static_cast<size_t>(p2) - 1;
            std::memcpy(out, c->password.data(), n * sizeof(wchar_t));
            out[n] = 0;
            return 1;
        }
        case UCM_NEEDPASSWORD:
            // The 8-bit fallback is only asked when the wide one gave nothing: nothing more to give.
            return -1;
        case UCM_CHANGEVOLUMEW:
        case UCM_CHANGEVOLUME:
            if (p2 == RAR_VOL_ASK) {
                c->missingVolume = true;
                return -1;
            }
            return 1;
        case UCM_PROCESSDATA: {
            if (c->fd < 0) return 1;
            auto size = static_cast<int64_t>(p2);
            if (size < 0) return -1;
            if (size > c->remaining) {
                c->fail = TOO_BIG;
                return -1;
            }
            if (!writeAll(c->fd, reinterpret_cast<const unsigned char*>(p1), static_cast<size_t>(size))) {
                c->fail = WRITE_FAILED;
                return -1;
            }
            c->remaining -= size;
            c->total += static_cast<uint64_t>(size);
            if (c->total - c->reported >= PROGRESS_STEP) {
                c->reported = c->total;
                if (!c->sink->progress(c->total)) {
                    c->fail = CANCELLED;
                    return -1;
                }
            }
            return 1;
        }
        case UCM_LARGEDICT:
            if (c->sink->allowDictionary(static_cast<uint64_t>(p1) * 1024u)) return 1;
            c->dictionaryRefused = true;
            return 0;
        default:
            return 0;
    }
}

int classify(int code, const Context& c, bool encrypted) {
    if (c.fail != OK) return c.fail;
    if (code == ERAR_SUCCESS) return OK;
    if (c.askedPassword && !c.hasPassword) return NEEDS_PASSWORD;
    if (c.missingVolume) return MISSING_VOLUME;
    if (c.dictionaryRefused) return DICT_TOO_LARGE;
    switch (code) {
        case ERAR_MISSING_PASSWORD: return NEEDS_PASSWORD;
        case ERAR_BAD_PASSWORD: return c.hasPassword ? BAD_PASSWORD : NEEDS_PASSWORD;
        case ERAR_BAD_DATA: return (encrypted || c.askedPassword) && c.hasPassword ? BAD_DATA_OR_PASSWORD : BAD_DATA;
        case ERAR_BAD_ARCHIVE:
        case ERAR_UNKNOWN_FORMAT: return c.askedPassword && c.hasPassword ? BAD_DATA_OR_PASSWORD : UNKNOWN_FORMAT;
        case ERAR_EOPEN:
        case ERAR_EREAD: return OPEN_FAILED;
        case ERAR_ECREATE:
        case ERAR_EWRITE: return WRITE_FAILED;
        case ERAR_NO_MEMORY: return NO_MEMORY;
        case ERAR_LARGE_DICT: return DICT_TOO_LARGE;
        default: return OTHER;
    }
}

}  // namespace

std::string toUtf8(const wchar_t* text) {
    std::string out;
    for (const wchar_t* p = text; *p != 0; p++) {
        auto cp = static_cast<uint32_t>(*p);
        if (cp > 0x10FFFF || (cp >= 0xD800 && cp <= 0xDFFF)) cp = 0xFFFD;
        if (cp < 0x80) {
            out += static_cast<char>(cp);
        } else if (cp < 0x800) {
            out += static_cast<char>(0xC0 | (cp >> 6));
            out += static_cast<char>(0x80 | (cp & 0x3F));
        } else if (cp < 0x10000) {
            out += static_cast<char>(0xE0 | (cp >> 12));
            out += static_cast<char>(0x80 | ((cp >> 6) & 0x3F));
            out += static_cast<char>(0x80 | (cp & 0x3F));
        } else {
            out += static_cast<char>(0xF0 | (cp >> 18));
            out += static_cast<char>(0x80 | ((cp >> 12) & 0x3F));
            out += static_cast<char>(0x80 | ((cp >> 6) & 0x3F));
            out += static_cast<char>(0x80 | (cp & 0x3F));
        }
    }
    return out;
}

std::vector<wchar_t> fromUtf16(const char16_t* text, size_t length) {
    std::vector<wchar_t> out;
    out.reserve(length);
    for (size_t i = 0; i < length; i++) {
        uint32_t u = text[i];
        if (u >= 0xD800 && u <= 0xDBFF && i + 1 < length && text[i + 1] >= 0xDC00 && text[i + 1] <= 0xDFFF) {
            u = 0x10000 + ((u - 0xD800) << 10) + (static_cast<uint32_t>(text[i + 1]) - 0xDC00);
            i++;
        } else if (u >= 0xD800 && u <= 0xDFFF) {
            u = 0xFFFD;
        }
        out.push_back(static_cast<wchar_t>(u));
    }
    return out;
}

const char* unrarVersion() { return UNRAR_VERSION_TEXT; }

int unrarDllVersion() { return RARGetDllVersion(); }

Summary extract(const char* path, const char16_t* password, size_t passwordLength, Sink& sink) {
    Summary summary;
    Context c;
    c.sink = &sink;
    if (password != nullptr && passwordLength > 0) {
        c.password = fromUtf16(password, passwordLength);
        c.hasPassword = true;
    }

    std::vector<char> name(path, path + std::strlen(path) + 1);
    RAROpenArchiveDataEx open{};
    open.ArcName = name.data();
    open.OpenMode = RAR_OM_EXTRACT;
    open.Callback = onUnrar;
    open.UserData = reinterpret_cast<LPARAM>(&c);

    HANDLE archive = RAROpenArchiveEx(&open);
    if (archive == nullptr || open.OpenResult != ERAR_SUCCESS) {
        if (archive != nullptr) RARCloseArchive(archive);
        summary.result = classify(open.OpenResult == ERAR_SUCCESS ? ERAR_UNKNOWN : static_cast<int>(open.OpenResult), c,
                                  (open.Flags & ROADF_ENCHEADERS) != 0);
        wipe(c.password);
        return summary;
    }

    auto header = std::make_unique<RARHeaderDataEx>();
    while (true) {
        std::memset(header.get(), 0, sizeof(RARHeaderDataEx));
        int read = RARReadHeaderEx(archive, header.get());
        if (read == ERAR_END_ARCHIVE) break;
        if (read != ERAR_SUCCESS) {
            summary.result = classify(read, c, (open.Flags & ROADF_ENCHEADERS) != 0);
            break;
        }

        Entry e;
        header->FileNameW[(sizeof(header->FileNameW) / sizeof(wchar_t)) - 1] = 0;
        e.name = toUtf8(header->FileNameW);
        e.size = (static_cast<uint64_t>(header->UnpSizeHigh) << 32) | header->UnpSize;
        bool encrypted = (header->Flags & RHDF_ENCRYPTED) != 0;
        if (header->Flags & RHDF_DIRECTORY) e.flags |= FLAG_DIR;
        if (encrypted) e.flags |= FLAG_ENCRYPTED;
        if (header->RedirType != 0) e.flags |= FLAG_LINK;

        int fd = sink.begin(e);
        if (fd == ABORT) {
            summary.result = CANCELLED;
            break;
        }
        // Folders and links are never extracted by UnRAR: no path from the archive is ever used.
        if (e.flags & (FLAG_DIR | FLAG_LINK)) fd = SKIP;
        c.fd = fd >= 0 ? fd : -1;
        c.remaining = fd >= 0 ? sink.budget() : 0;
        c.fail = OK;

        int done = RARProcessFileW(archive, fd >= 0 ? RAR_TEST : RAR_SKIP, nullptr, nullptr);
        c.fd = -1;
        int code = classify(done, c, encrypted);
        sink.finished(e, code);
        if (code != OK) {
            summary.result = code;
            break;
        }
        if (fd >= 0) summary.files++;
    }
    summary.bytes = c.total;
    RARCloseArchive(archive);
    wipe(c.password);
    return summary;
}

}  // namespace partage
