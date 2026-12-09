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

// Drives UnRAR through its documented « DLL » interface (dll.hpp): every entry is announced to a
// Sink, which decides where its bytes go (a file descriptor it opened) and how many it accepts.
// Nothing here creates a file or follows a path from the archive: that is the app's job.
#pragma once

#include <cstdint>
#include <string>
#include <vector>

namespace partage {

// Same numbers as RarContract.RESULT_* on the Kotlin side.
enum Result : int {
    OK = 0,
    NEEDS_PASSWORD = 1,
    BAD_PASSWORD = 2,
    MISSING_VOLUME = 3,
    BAD_DATA = 4,
    UNKNOWN_FORMAT = 5,
    OPEN_FAILED = 6,
    CANCELLED = 7,
    WRITE_FAILED = 8,
    TOO_BIG = 9,
    NO_MEMORY = 10,
    DICT_TOO_LARGE = 11,
    BAD_DATA_OR_PASSWORD = 12,
    OTHER = 99,
};

enum Flags : int { FLAG_DIR = 1, FLAG_ENCRYPTED = 2, FLAG_LINK = 4 };

struct Entry {
    std::string name;  // UTF-8, as stored in the archive (never trusted as a path)
    uint64_t size = 0;
    int flags = 0;
};

// Begin values.
constexpr int SKIP = -1;
constexpr int ABORT = -2;

class Sink {
public:
    virtual ~Sink() = default;
    // A file descriptor open for writing, or SKIP, or ABORT. Called for every entry, directories
    // and links included (they are always skipped: the app creates folders itself).
    virtual int begin(const Entry& entry) = 0;
    // Bytes that may be written for the entry begin() just accepted.
    virtual int64_t budget() = 0;
    // Total bytes written so far; false cancels.
    virtual bool progress(uint64_t total) = 0;
    // The entry is over (code: a Result). The sink closes its descriptor here.
    virtual void finished(const Entry& entry, int code) = 0;
    // Whether to allocate this much memory for the archive's dictionary.
    virtual bool allowDictionary(uint64_t bytes) = 0;
};

struct Summary {
    int result = OK;
    uint64_t files = 0;
    uint64_t bytes = 0;
};

// Extracts the archive whose first volume is at [path]. [password]: UTF-16 code units straight from
// Java, or nullptr; the copy made here is wiped before returning. Following volumes are looked up
// next to [path] under their usual names (name.part2.rar, name.r00…).
Summary extract(const char* path, const char16_t* password, size_t passwordLength, Sink& sink);

// Version of the UnRAR source this was built from, e.g. "7.3.2", and of its DLL interface.
const char* unrarVersion();
int unrarDllVersion();

// UTF-32 (wchar_t on Android and Linux) to UTF-8; invalid code points become U+FFFD.
std::string toUtf8(const wchar_t* text);
// UTF-16 (Java chars) to wchar_t, surrogate pairs joined; lone surrogates become U+FFFD.
std::vector<wchar_t> fromUtf16(const char16_t* text, size_t length);

}  // namespace partage
