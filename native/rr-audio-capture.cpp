// Replay & Rollback WASAPI loopback audio capture helper (Windows x64).
// Captures the selected playback device (or the system default) via PortAudio (MIT),
// including every app that renders to it (game, voice chat, music, browser).
// Writes a continuous 48 kHz stereo 16-bit PCM WAV file.
//
// Modes:
//   rr-audio-capture --list
//       prints "DEFAULT\t<device name>" and "DEVICE\t<device name>" lines and exits.
//   rr-audio-capture <output.wav> [--device <name>] [--seconds N]
//       captures until "stop"/anything is written to stdin, stdin closes, or N seconds pass.
//       On success prints "READY rate=48000 channels=2 device=<name>" and later "DONE frames=N".
//
// Build (see native/build-audio-helper.ps1): links libportaudio.a built from PortAudio sources.
#include <portaudio.h>
#include <pa_win_wasapi.h>

#include <windows.h>
#include <shellapi.h>
#include <cstdio>
#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <cmath>
#include <cwchar>
#include <vector>
#include <string>
#include <atomic>
#include <mutex>
#include <thread>
#include <chrono>
#include <algorithm>

static const int OUT_RATE = 48000;
static const int OUT_CHANNELS = 2;

static std::atomic<bool> g_stop{false};
static std::atomic<bool> g_ready{false};
static std::mutex g_mu;
static std::vector<float> g_frames; // interleaved stereo float samples pushed by the callback
static FILE* g_wav = nullptr;
static int g_in_rate = OUT_RATE;

static void put16(uint8_t* p, uint16_t v) { p[0] = (uint8_t)(v & 0xFF); p[1] = (uint8_t)((v >> 8) & 0xFF); }
static void put32(uint8_t* p, uint32_t v) {
    p[0] = (uint8_t)(v & 0xFF); p[1] = (uint8_t)((v >> 8) & 0xFF);
    p[2] = (uint8_t)((v >> 16) & 0xFF); p[3] = (uint8_t)((v >> 24) & 0xFF);
}

static bool writeHeader(FILE* f, uint32_t dataBytes) {
    if (fseek(f, 0, SEEK_SET) != 0) return false;
    uint8_t h[44];
    memcpy(h, "RIFF", 4);
    put32(h + 4, 36u + dataBytes);
    memcpy(h + 8, "WAVE", 4);
    memcpy(h + 12, "fmt ", 4);
    put32(h + 16, 16);
    put16(h + 20, 1); // PCM
    put16(h + 22, OUT_CHANNELS);
    put32(h + 24, OUT_RATE);
    put32(h + 28, OUT_RATE * OUT_CHANNELS * 2);
    put16(h + 32, OUT_CHANNELS * 2);
    put16(h + 34, 16);
    memcpy(h + 36, "data", 4);
    put32(h + 40, dataBytes);
    if (fwrite(h, 1, 44, f) != 44) return false;
    fflush(f);
    return fseek(f, 0, SEEK_END) == 0;
}

static inline int16_t toS16(float v) {
    if (!(v == v)) return 0;
    if (v > 1.0f) v = 1.0f;
    if (v < -1.0f) v = -1.0f;
    long s = lrintf(v * 32767.0f);
    if (s > 32767) s = 32767;
    if (s < -32768) s = -32768;
    return (int16_t)s;
}

static int paCallback(const void* input, void* output, unsigned long frameCount,
                      const PaStreamCallbackTimeInfo* timeInfo, PaStreamCallbackFlags statusFlags, void* userData) {
    (void)output; (void)timeInfo; (void)statusFlags; (void)userData;
    std::lock_guard<std::mutex> lock(g_mu);
    size_t old = g_frames.size();
    g_frames.resize(old + (size_t)frameCount * OUT_CHANNELS);
    if (input != nullptr) {
        memcpy(g_frames.data() + old, input, (size_t)frameCount * OUT_CHANNELS * sizeof(float));
    } else {
        std::fill(g_frames.begin() + (ptrdiff_t)old, g_frames.end(), 0.0f);
    }
    return paContinue;
}

struct Resampler {
    std::vector<float> pending;
    double pos = 0.0;
    std::vector<int16_t> out;

    void transform(const float* stereo, size_t frames) {
        out.clear();
        if (frames == 0) return;
        pending.insert(pending.end(), stereo, stereo + frames * 2);
        size_t avail = pending.size() / 2;
        if (g_in_rate == OUT_RATE) {
            out.resize(avail * 2);
            for (size_t i = 0; i < avail * 2; i++) out[i] = toS16(pending[i]);
            pending.clear();
            pos = 0.0;
            return;
        }
        double step = (double)g_in_rate / (double)OUT_RATE;
        while (avail >= 2 && pos + 1.0 < (double)avail) {
            size_t i = (size_t)pos;
            float frac = (float)(pos - (double)i);
            float l0 = pending[i * 2], l1 = pending[(i + 1) * 2];
            float r0 = pending[i * 2 + 1], r1 = pending[(i + 1) * 2 + 1];
            out.push_back(toS16(l0 + (l1 - l0) * frac));
            out.push_back(toS16(r0 + (r1 - r0) * frac));
            pos += step;
        }
        size_t consume = (size_t)pos;
        if (consume > 0) {
            if (consume > avail) consume = avail;
            pending.erase(pending.begin(), pending.begin() + (ptrdiff_t)(consume * 2));
            pos -= (double)consume;
        }
    }
};

static std::string baseName(const char* raw) {
    std::string s = raw ? raw : "";
    const std::string suffix = " [Loopback]";
    if (s.size() > suffix.size() && s.compare(s.size() - suffix.size(), suffix.size(), suffix) == 0) {
        s.resize(s.size() - suffix.size());
    }
    return s;
}

static bool equalsIgnoreCase(const std::string& a, const std::string& b) {
    if (a.size() != b.size()) return false;
    for (size_t i = 0; i < a.size(); i++) {
        unsigned char ca = (unsigned char)tolower((unsigned char)a[i]);
        unsigned char cb = (unsigned char)tolower((unsigned char)b[i]);
        if (ca != cb) return false;
    }
    return true;
}

static std::string lowerCopy(std::string s) {
    for (char& c : s) c = (char)tolower((unsigned char)c);
    return s;
}

struct LoopbackDevice {
    int index;
    std::string name;
};

static std::vector<LoopbackDevice> listLoopbacks() {
    std::vector<LoopbackDevice> out;
    int count = Pa_GetDeviceCount();
    for (int i = 0; i < count; i++) {
        const PaDeviceInfo* info = Pa_GetDeviceInfo(i);
        if (!info || info->maxInputChannels <= 0 || !info->name) continue;
        if (PaWasapi_IsLoopback(i) != 1) continue;
        out.push_back({i, baseName(info->name)});
    }
    return out;
}

/** Loopback device matching the current default render endpoint (WASAPI default preferred). */
static int defaultLoopbackIndex(const std::vector<LoopbackDevice>& loops) {
    if (loops.empty()) return -1;
    int defaultOut = Pa_GetDefaultOutputDevice();
    const PaDeviceInfo* render = defaultOut >= 0 ? Pa_GetDeviceInfo(defaultOut) : nullptr;
    PaHostApiIndex wasapi = Pa_HostApiTypeIdToHostApiIndex(paWASAPI);
    if (wasapi >= 0) {
        const PaHostApiInfo* hai = Pa_GetHostApiInfo(wasapi);
        if (hai && hai->defaultOutputDevice >= 0) {
            const PaDeviceInfo* wi = Pa_GetDeviceInfo(hai->defaultOutputDevice);
            if (wi && (render == nullptr || wi->hostApi == wasapi)) {
                render = wi;
            }
        }
    }
    if (render && render->name) {
        std::string wanted = render->name;
        for (const auto& d : loops) {
            if (equalsIgnoreCase(d.name, wanted)) return d.index;
        }
        for (const auto& d : loops) {
            if (lowerCopy(d.name).find(lowerCopy(wanted)) != std::string::npos) return d.index;
        }
    }
    return loops.front().index;
}

/**
 * Picks the loopback device. With a non-empty filter, prefers exact name, then case-insensitive
 * substring; when nothing matches it falls back to the system default (caller gets fallback=true).
 */
static int selectLoopback(const std::vector<LoopbackDevice>& loops, const std::string& filter,
                          std::string& chosenName, bool& fallback) {
    fallback = false;
    int def = defaultLoopbackIndex(loops);
    if (filter.empty()) {
        for (const auto& d : loops) if (d.index == def) { chosenName = d.name; break; }
        return def;
    }
    for (const auto& d : loops) {
        if (equalsIgnoreCase(d.name, filter)) { chosenName = d.name; return d.index; }
    }
    std::string lowFilter = lowerCopy(filter);
    for (const auto& d : loops) {
        if (lowerCopy(d.name).find(lowFilter) != std::string::npos) { chosenName = d.name; return d.index; }
    }
    fallback = true;
    for (const auto& d : loops) if (d.index == def) { chosenName = d.name; break; }
    return def;
}

// Command-line arguments arrive from Java/Unicode as UTF-16. Convert them to UTF-8 ourselves so
// Cyrillic device names (e.g. "Динамики (H2039BG)") match PortAudio's UTF-8 names on any locale.
static std::string wideToUtf8(const wchar_t* w) {
    if (!w) return "";
    int n = WideCharToMultiByte(CP_UTF8, 0, w, -1, nullptr, 0, nullptr, nullptr);
    if (n <= 1) return "";
    std::string s((size_t)(n - 1), '\0');
    WideCharToMultiByte(CP_UTF8, 0, w, -1, &s[0], n, nullptr, nullptr);
    return s;
}

static std::wstring utf8ToWide(const std::string& s) {
    if (s.empty()) return L"";
    int n = MultiByteToWideChar(CP_UTF8, 0, s.c_str(), -1, nullptr, 0);
    if (n <= 1) return L"";
    std::wstring w((size_t)(n - 1), L'\0');
    MultiByteToWideChar(CP_UTF8, 0, s.c_str(), -1, &w[0], n);
    return w;
}

int main(int argc, char** argv) {
    (void)argc; (void)argv;
    int wargc = 0;
    LPWSTR* wargv = CommandLineToArgvW(GetCommandLineW(), &wargc);
    std::vector<std::string> args;
    if (wargv) {
        args.reserve((size_t)wargc);
        for (int i = 0; i < wargc; i++) args.push_back(wideToUtf8(wargv[i]));
        LocalFree(wargv);
    }
    if (args.size() < 2) {
        fprintf(stderr, "usage: rr-audio-capture <output.wav> [--device <name>] [--seconds N]\n");
        return 2;
    }
    std::string outPath = args[1];
    double maxSeconds = 0.0;
    std::string deviceFilter;
    bool listMode = outPath == "--list";
    for (size_t i = 2; i < args.size(); i++) {
        if (args[i] == "--seconds" && i + 1 < args.size()) maxSeconds = atof(args[++i].c_str());
        else if (args[i] == "--device" && i + 1 < args.size()) deviceFilter = args[++i];
    }

    PaError err = Pa_Initialize();
    if (err != paNoError) {
        fprintf(stderr, "Pa_Initialize failed: %s\n", Pa_GetErrorText(err));
        return 5;
    }
    std::vector<LoopbackDevice> loops = listLoopbacks();
    if (listMode) {
        int def = defaultLoopbackIndex(loops);
        for (const auto& d : loops) if (d.index == def) { printf("DEFAULT\t%s\n", d.name.c_str()); break; }
        for (const auto& d : loops) printf("DEVICE\t%s\n", d.name.c_str());
        fflush(stdout);
        Pa_Terminate();
        return loops.empty() ? 6 : 0;
    }

    std::wstring wOutPath = utf8ToWide(outPath);
    g_wav = wOutPath.empty() ? nullptr : _wfopen(wOutPath.c_str(), L"wb");
    if (!g_wav) {
        fprintf(stderr, "cannot open output: %s\n", outPath.c_str());
        Pa_Terminate();
        return 3;
    }
    if (!writeHeader(g_wav, 0)) {
        fprintf(stderr, "cannot write wav header\n");
        fclose(g_wav);
        Pa_Terminate();
        return 4;
    }

    if (loops.empty()) {
        fprintf(stderr, "no WASAPI loopback device found\n");
        fclose(g_wav);
        Pa_Terminate();
        return 6;
    }
    std::string chosenName;
    bool fallback = false;
    int loop = selectLoopback(loops, deviceFilter, chosenName, fallback);
    if (loop < 0) {
        fprintf(stderr, "no WASAPI loopback device found\n");
        fclose(g_wav);
        Pa_Terminate();
        return 6;
    }
    if (fallback) {
        fprintf(stderr, "requested device not found, using default\n");
    }

    const PaDeviceInfo* loopInfo = Pa_GetDeviceInfo(loop);
    g_in_rate = loopInfo && loopInfo->defaultSampleRate > 0 ? (int)llround(loopInfo->defaultSampleRate) : OUT_RATE;
    PaStreamParameters in{};
    in.device = loop;
    in.channelCount = OUT_CHANNELS;
    in.sampleFormat = paFloat32;
    in.suggestedLatency = loopInfo ? loopInfo->defaultLowInputLatency : 0.05;
    in.hostApiSpecificStreamInfo = nullptr;
    PaStream* stream = nullptr;
    err = Pa_OpenStream(&stream, &in, nullptr, g_in_rate, 480, paNoFlag, paCallback, nullptr);
    if (err != paNoError) {
        fprintf(stderr, "Pa_OpenStream failed: %s\n", Pa_GetErrorText(err));
        fclose(g_wav);
        Pa_Terminate();
        return 7;
    }
    err = Pa_StartStream(stream);
    if (err != paNoError) {
        fprintf(stderr, "Pa_StartStream failed: %s\n", Pa_GetErrorText(err));
        Pa_CloseStream(stream);
        fclose(g_wav);
        Pa_Terminate();
        return 8;
    }

    // Parent stop protocol: any line on stdin or EOF stops capture.
    std::thread inputThread([]() {
        char buf[64];
        if (fgets(buf, sizeof(buf), stdin) != nullptr) g_stop = true;
        else g_stop = true;
    });
    inputThread.detach();

    g_ready = true;
    printf("READY rate=%d channels=%d device=%s\n", OUT_RATE, OUT_CHANNELS, chosenName.c_str());
    fflush(stdout);

    Resampler rs;
    std::vector<float> local;
    uint64_t totalOutFrames = 0;
    const uint64_t maxFrames = maxSeconds > 0.0 ? (uint64_t)llround(maxSeconds * OUT_RATE) : 0;
    auto startTime = std::chrono::steady_clock::now();
    auto lastFlush = startTime;

    while (!g_stop.load()) {
        local.clear();
        {
            std::lock_guard<std::mutex> lock(g_mu);
            local.swap(g_frames);
        }
        if (!local.empty()) {
            rs.transform(local.data(), local.size() / OUT_CHANNELS);
            if (!rs.out.empty()) {
                fwrite(rs.out.data(), sizeof(int16_t), rs.out.size(), g_wav);
                totalOutFrames += rs.out.size() / 2;
            }
        }

        // PortAudio delivers silence callbacks while nothing is playing on most systems. Add a
        // wall-clock guard so the WAV timeline stays continuous even if an endpoint stops
        // producing loopback callbacks during long silence.
        auto now = std::chrono::steady_clock::now();
        double elapsed = std::chrono::duration<double>(now - startTime).count();
        uint64_t target = (uint64_t)floor(elapsed * OUT_RATE);
        if (totalOutFrames + (OUT_RATE / 50) < target) {
            uint64_t pad = target - totalOutFrames;
            if (pad > (uint64_t)OUT_RATE) pad = (uint64_t)OUT_RATE;
            std::vector<int16_t> zeros((size_t)pad * OUT_CHANNELS, 0);
            fwrite(zeros.data(), sizeof(int16_t), zeros.size(), g_wav);
            totalOutFrames += pad;
        }
        if (maxFrames > 0 && totalOutFrames >= maxFrames) break;
        if (std::chrono::duration<double>(now - lastFlush).count() >= 0.02) {
            fflush(g_wav);
            lastFlush = now;
        }
        Sleep(8);
    }

    if (maxFrames > 0 && totalOutFrames < maxFrames) {
        uint64_t pad = maxFrames - totalOutFrames;
        std::vector<int16_t> zeros((size_t)pad * OUT_CHANNELS, 0);
        fwrite(zeros.data(), sizeof(int16_t), zeros.size(), g_wav);
        totalOutFrames += pad;
    }

    Pa_StopStream(stream);
    Pa_CloseStream(stream);
    Pa_Terminate();

    fflush(g_wav);
    uint64_t dataBytes = totalOutFrames * OUT_CHANNELS * 2;
    if (dataBytes > 0xFFFFFF00ULL) dataBytes = 0xFFFFFF00ULL;
    writeHeader(g_wav, (uint32_t)dataBytes);
    fclose(g_wav);
    g_wav = nullptr;
    printf("DONE frames=%llu\n", (unsigned long long)totalOutFrames);
    fflush(stdout);
    return 0;
}
