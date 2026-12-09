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

// Bridge between fr.lillite.partage.rar.UnrarNative (Kotlin) and the driver. The password is copied
// once, wiped here after use, and never logged; the Kotlin side wipes its own array.
#include <jni.h>

#include <string>
#include <vector>

#include "partage_unrar.hpp"

namespace {

// UTF-8 (from the driver) to UTF-16 for NewString: NewStringUTF wants « modified » UTF-8, which
// has no 4-byte sequences, and would reject names with emoji.
std::u16string utf16(const std::string& s) {
    std::u16string out;
    for (size_t i = 0; i < s.size();) {
        auto b = static_cast<unsigned char>(s[i]);
        uint32_t cp;
        size_t n;
        if (b < 0x80) { cp = b; n = 1; }
        else if ((b >> 5) == 6) { cp = b & 0x1F; n = 2; }
        else if ((b >> 4) == 14) { cp = b & 0x0F; n = 3; }
        else { cp = b & 0x07; n = 4; }
        if (i + n > s.size()) { out.push_back(0xFFFD); break; }
        for (size_t k = 1; k < n; k++) cp = (cp << 6) | (static_cast<unsigned char>(s[i + k]) & 0x3F);
        i += n;
        if (cp >= 0x10000) {
            cp -= 0x10000;
            out.push_back(static_cast<char16_t>(0xD800 + (cp >> 10)));
            out.push_back(static_cast<char16_t>(0xDC00 + (cp & 0x3FF)));
        } else {
            out.push_back(static_cast<char16_t>(cp));
        }
    }
    return out;
}

class JavaSink : public partage::Sink {
public:
    JavaSink(JNIEnv* env, jobject sink) : env_(env), sink_(sink) {
        jclass c = env->GetObjectClass(sink);
        begin_ = env->GetMethodID(c, "begin", "(Ljava/lang/String;JI)I");
        budget_ = env->GetMethodID(c, "budget", "()J");
        progress_ = env->GetMethodID(c, "progress", "(J)Z");
        finished_ = env->GetMethodID(c, "finished", "(I)V");
        dictionary_ = env->GetMethodID(c, "allowDictionary", "(J)Z");
        env->DeleteLocalRef(c);
    }

    bool ready() const { return begin_ && budget_ && progress_ && finished_ && dictionary_; }

    int begin(const partage::Entry& e) override {
        std::u16string name = utf16(e.name);
        jstring s = env_->NewString(reinterpret_cast<const jchar*>(name.data()), static_cast<jsize>(name.size()));
        if (s == nullptr) { env_->ExceptionClear(); return partage::ABORT; }
        jint fd = env_->CallIntMethod(sink_, begin_, s, static_cast<jlong>(e.size), static_cast<jint>(e.flags));
        env_->DeleteLocalRef(s);
        return failed() ? partage::ABORT : fd;
    }

    int64_t budget() override {
        jlong b = env_->CallLongMethod(sink_, budget_);
        return failed() ? 0 : b;
    }

    bool progress(uint64_t total) override {
        jboolean go = env_->CallBooleanMethod(sink_, progress_, static_cast<jlong>(total));
        return !failed() && go;
    }

    void finished(const partage::Entry&, int code) override {
        env_->CallVoidMethod(sink_, finished_, static_cast<jint>(code));
        failed();
    }

    bool allowDictionary(uint64_t bytes) override {
        jboolean ok = env_->CallBooleanMethod(sink_, dictionary_, static_cast<jlong>(bytes));
        return !failed() && ok;
    }

private:
    // A Kotlin exception in a callback stops the extraction cleanly instead of crashing.
    bool failed() {
        if (!env_->ExceptionCheck()) return false;
        env_->ExceptionClear();
        return true;
    }

    JNIEnv* env_;
    jobject sink_;
    jmethodID begin_ = nullptr, budget_ = nullptr, progress_ = nullptr, finished_ = nullptr, dictionary_ = nullptr;
};

}  // namespace

extern "C" JNIEXPORT jlongArray JNICALL
Java_fr_lillite_partage_rar_UnrarNative_extract(JNIEnv* env, jobject, jstring path, jcharArray password, jobject sink) {
    jlongArray out = env->NewLongArray(3);
    if (out == nullptr) return nullptr;
    jlong values[3] = {partage::OTHER, 0, 0};

    JavaSink bridge(env, sink);
    const char* p = env->GetStringUTFChars(path, nullptr);
    if (p != nullptr && bridge.ready()) {
        std::vector<char16_t> pw;
        if (password != nullptr) {
            jsize n = env->GetArrayLength(password);
            pw.resize(static_cast<size_t>(n));
            env->GetCharArrayRegion(password, 0, n, reinterpret_cast<jchar*>(pw.data()));
        }
        partage::Summary s = partage::extract(p, pw.empty() ? nullptr : pw.data(), pw.size(), bridge);
        volatile char16_t* wipe = pw.data();
        for (size_t i = 0; i < pw.size(); i++) wipe[i] = 0;
        values[0] = s.result;
        values[1] = static_cast<jlong>(s.files);
        values[2] = static_cast<jlong>(s.bytes);
    } else if (env->ExceptionCheck()) {
        env->ExceptionClear();
    }
    if (p != nullptr) env->ReleaseStringUTFChars(path, p);
    env->SetLongArrayRegion(out, 0, 3, values);
    return out;
}

extern "C" JNIEXPORT jstring JNICALL
Java_fr_lillite_partage_rar_UnrarNative_version(JNIEnv* env, jobject) {
    std::string v = std::string(partage::unrarVersion()) + " (DLL " + std::to_string(partage::unrarDllVersion()) + ")";
    return env->NewStringUTF(v.c_str());
}
