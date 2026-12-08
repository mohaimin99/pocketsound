// PocketSound.exe: the PocketSound server as a notification-area (tray) app.
//
// Runs the same Streamer as the console server. The tray icon shows the state (idle, streaming,
// error) and its tooltip says it in words; the menu lists connected phones and holds the settings.
// Settings live in HKCU\Software\PocketSound; the log is %LOCALAPPDATA%\PocketSound\pocketsound.log.

#include "streamer.hpp"
#include "../res/resource.h"

#include <windows.h>
#include <commctrl.h>
#include <shellapi.h>
#include <shlobj.h>
#include <timeapi.h>
#include <windowsx.h>

#include <cstdio>
#include <share.h>
#include <iostream>
#include <iterator>
#include <mutex>
#include <streambuf>
#include <string>

namespace {

using pocketsound::Streamer;

constexpr wchar_t kAppName[] = L"PocketSound";
constexpr wchar_t kRegKey[] = L"Software\\PocketSound";
constexpr wchar_t kRunKey[] = L"Software\\Microsoft\\Windows\\CurrentVersion\\Run";
constexpr wchar_t kRepoUrl[] = L"https://github.com/mohaimin99/pocketsound";
constexpr UINT WM_TRAY = WM_APP + 1;
constexpr UINT_PTR kTimerStatus = 1;
constexpr UINT kTrayId = 1;

enum Cmd : UINT {
    CMD_PAUSE = 100,
    CMD_RETRY,
    CMD_REDUNDANCY,
    CMD_AUTOSTART,
    CMD_OPEN_LOG,
    CMD_FIREWALL,
    CMD_ABOUT,
    CMD_QUIT,
    CMD_BITRATE_BASE = 200,  // + kbps index
    CMD_FRAME_BASE = 300,    // + frame index
};

constexpr int kBitrates[] = {320, 256, 192, 128, 96, 64};
struct FrameChoice { int samples; const wchar_t *label; };
constexpr FrameChoice kFrames[] = {
    {120, L"2.5 ms (lowest delay, more Wi-Fi traffic)"},
    {240, L"5 ms (recommended)"},
    {480, L"10 ms (fewest packets)"},
};

// --- Settings ------------------------------------------------------------------------------

struct Settings {
    DWORD port = psp::DEFAULT_PORT;
    DWORD bitrate_kbps = 320;
    DWORD frame_samples = 240;
    DWORD redundancy = 1;
    DWORD first_run_done = 0;
    std::wstring display_name;  // REG_SZ "DisplayName": name phones show; empty = computer name
};

DWORD reg_get(HKEY key, const wchar_t *name, DWORD def) {
    DWORD value = 0, size = sizeof(value), type = 0;
    if (RegQueryValueExW(key, name, nullptr, &type, reinterpret_cast<BYTE *>(&value), &size) == ERROR_SUCCESS &&
        type == REG_DWORD)
        return value;
    return def;
}

Settings load_settings() {
    Settings s;
    HKEY key;
    if (RegOpenKeyExW(HKEY_CURRENT_USER, kRegKey, 0, KEY_READ, &key) == ERROR_SUCCESS) {
        s.port = reg_get(key, L"Port", s.port);
        s.bitrate_kbps = reg_get(key, L"BitrateKbps", s.bitrate_kbps);
        s.frame_samples = reg_get(key, L"FrameSamples", s.frame_samples);
        s.redundancy = reg_get(key, L"Redundancy", s.redundancy);
        s.first_run_done = reg_get(key, L"FirstRunDone", s.first_run_done);
        wchar_t name[64] = {0};
        DWORD size = sizeof(name) - sizeof(wchar_t), type = 0;
        if (RegQueryValueExW(key, L"DisplayName", nullptr, &type, reinterpret_cast<BYTE *>(name), &size) == ERROR_SUCCESS &&
            type == REG_SZ)
            s.display_name = name;
        RegCloseKey(key);
    }
    if (pocketsound::frame_samples_for_ms(s.frame_samples / 48.0) == 0) s.frame_samples = 240;
    if (s.port == 0 || s.port > 65535) s.port = psp::DEFAULT_PORT;
    return s;
}

void save_settings(const Settings &s) {
    HKEY key;
    if (RegCreateKeyExW(HKEY_CURRENT_USER, kRegKey, 0, nullptr, 0, KEY_WRITE, nullptr, &key, nullptr) != ERROR_SUCCESS)
        return;
    auto put = [&](const wchar_t *name, DWORD v) {
        RegSetValueExW(key, name, 0, REG_DWORD, reinterpret_cast<const BYTE *>(&v), sizeof(v));
    };
    put(L"Port", s.port);
    put(L"BitrateKbps", s.bitrate_kbps);
    put(L"FrameSamples", s.frame_samples);
    put(L"Redundancy", s.redundancy);
    put(L"FirstRunDone", s.first_run_done);
    RegCloseKey(key);
}

std::wstring exe_path() {
    wchar_t buf[MAX_PATH];
    GetModuleFileNameW(nullptr, buf, MAX_PATH);
    return buf;
}

bool autostart_enabled() {
    HKEY key;
    if (RegOpenKeyExW(HKEY_CURRENT_USER, kRunKey, 0, KEY_READ, &key) != ERROR_SUCCESS) return false;
    const bool present = RegQueryValueExW(key, kAppName, nullptr, nullptr, nullptr, nullptr) == ERROR_SUCCESS;
    RegCloseKey(key);
    return present;
}

void set_autostart(bool on) {
    HKEY key;
    if (RegOpenKeyExW(HKEY_CURRENT_USER, kRunKey, 0, KEY_WRITE, &key) != ERROR_SUCCESS) return;
    if (on) {
        const std::wstring cmd = L"\"" + exe_path() + L"\"";
        RegSetValueExW(key, kAppName, 0, REG_SZ, reinterpret_cast<const BYTE *>(cmd.c_str()),
                       static_cast<DWORD>((cmd.size() + 1) * sizeof(wchar_t)));
    } else {
        RegDeleteValueW(key, kAppName);
    }
    RegCloseKey(key);
}

// --- Log file ------------------------------------------------------------------------------

// std::cout/std::cerr are written from several threads; this buffer serialises the writes.
class LockedFileBuf : public std::streambuf {
public:
    explicit LockedFileBuf(FILE *f) : f_(f) {}
protected:
    int_type overflow(int_type ch) override {
        if (ch == traits_type::eof()) return traits_type::not_eof(ch);
        std::lock_guard<std::mutex> lock(m_);
        std::fputc(ch, f_);
        if (ch == '\n') std::fflush(f_);
        return ch;
    }
    std::streamsize xsputn(const char *s, std::streamsize n) override {
        std::lock_guard<std::mutex> lock(m_);
        const auto w = std::fwrite(s, 1, static_cast<size_t>(n), f_);
        std::fflush(f_);
        return static_cast<std::streamsize>(w);
    }
private:
    FILE *f_;
    std::mutex m_;
};

std::wstring g_log_path;

void open_log() {
    PWSTR base = nullptr;
    if (FAILED(SHGetKnownFolderPath(FOLDERID_LocalAppData, 0, nullptr, &base))) return;
    std::wstring dir = std::wstring(base) + L"\\PocketSound";
    CoTaskMemFree(base);
    CreateDirectoryW(dir.c_str(), nullptr);
    g_log_path = dir + L"\\pocketsound.log";
    const std::wstring old = dir + L"\\pocketsound.old.log";
    MoveFileExW(g_log_path.c_str(), old.c_str(), MOVEFILE_REPLACE_EXISTING);  // keep the previous run
    // Shared for reading, so "Open log" (Notepad) works while the app is running.
    FILE *f = _wfsopen(g_log_path.c_str(), L"w", _SH_DENYWR);
    if (!f) return;
    static LockedFileBuf buf(f);
    std::cout.rdbuf(&buf);
    std::cerr.rdbuf(&buf);
}

// --- Tray app ------------------------------------------------------------------------------

enum class State { Idle, Streaming, Paused, Error };

struct App {
    HINSTANCE inst = nullptr;
    HWND hwnd = nullptr;
    UINT taskbar_created = 0;
    Settings settings;
    Streamer streamer;
    bool paused = false;
    State shown_state = State::Error;
    std::wstring shown_tip;
};
App g;

std::wstring widen(const std::string &s) {
    if (s.empty()) return {};
    const int n = MultiByteToWideChar(CP_UTF8, 0, s.data(), static_cast<int>(s.size()), nullptr, 0);
    std::wstring w(static_cast<size_t>(n), L'\0');
    MultiByteToWideChar(CP_UTF8, 0, s.data(), static_cast<int>(s.size()), w.data(), n);
    return w;
}

Streamer::Options options_from_settings() {
    Streamer::Options o;
    o.port = static_cast<uint16_t>(g.settings.port);
    o.bitrate_kbps = static_cast<int>(g.settings.bitrate_kbps);
    o.frame_samples = static_cast<int>(g.settings.frame_samples);
    o.redundancy = g.settings.redundancy != 0;
    if (!g.settings.display_name.empty()) {
        const int n = WideCharToMultiByte(CP_UTF8, 0, g.settings.display_name.c_str(), -1, nullptr, 0, nullptr, nullptr);
        std::string utf8(static_cast<size_t>(n > 0 ? n - 1 : 0), '\0');
        WideCharToMultiByte(CP_UTF8, 0, g.settings.display_name.c_str(), -1, utf8.data(), n, nullptr, nullptr);
        o.name = utf8;
    }
    return o;
}

void start_streaming() {
    g.paused = false;
    g.streamer.start(options_from_settings());
}

State current_state(const Streamer::Status &st) {
    if (g.paused) return State::Paused;
    if (!st.running) return State::Error;
    return st.clients.empty() ? State::Idle : State::Streaming;
}

std::wstring status_text(const Streamer::Status &st, State state) {
    switch (state) {
        case State::Paused: return L"Paused";
        case State::Error: return L"Not running: " + widen(st.error);
        case State::Idle: return L"Ready. Waiting for a phone";
        case State::Streaming:
            return st.clients.size() == 1 ? L"Streaming to 1 phone"
                                          : L"Streaming to " + std::to_wstring(st.clients.size()) + L" phones";
    }
    return {};
}

void notify_balloon(const std::wstring &title, const std::wstring &text, bool error) {
    NOTIFYICONDATAW nid{sizeof(nid)};
    nid.hWnd = g.hwnd;
    nid.uID = kTrayId;
    nid.uFlags = NIF_INFO;
    nid.dwInfoFlags = error ? NIIF_ERROR : NIIF_INFO;
    wcsncpy_s(nid.szInfoTitle, title.c_str(), _TRUNCATE);
    wcsncpy_s(nid.szInfo, text.c_str(), _TRUNCATE);
    Shell_NotifyIconW(NIM_MODIFY, &nid);
}

HICON load_icon(int id) {
    HICON icon = nullptr;
    LoadIconMetric(g.inst, MAKEINTRESOURCEW(id), LIM_SMALL, &icon);
    return icon;
}

void update_tray(bool force) {
    const auto st = g.streamer.status();
    const State state = current_state(st);
    const std::wstring tip = std::wstring(kAppName) + L": " + status_text(st, state);
    if (!force && state == g.shown_state && tip == g.shown_tip) return;

    NOTIFYICONDATAW nid{sizeof(nid)};
    nid.hWnd = g.hwnd;
    nid.uID = kTrayId;
    nid.uFlags = NIF_ICON | NIF_TIP | NIF_SHOWTIP;
    const int icon_id = state == State::Streaming ? IDI_TRAY_STREAMING
                       : state == State::Error   ? IDI_TRAY_ERROR
                                                 : IDI_TRAY_IDLE;
    nid.hIcon = load_icon(icon_id);
    wcsncpy_s(nid.szTip, tip.c_str(), _TRUNCATE);
    Shell_NotifyIconW(NIM_MODIFY, &nid);
    if (nid.hIcon) DestroyIcon(nid.hIcon);

    if (state == State::Error && g.shown_state != State::Error)
        notify_balloon(L"PocketSound stopped", widen(st.error), true);
    g.shown_state = state;
    g.shown_tip = tip;
}

void add_tray_icon() {
    NOTIFYICONDATAW nid{sizeof(nid)};
    nid.hWnd = g.hwnd;
    nid.uID = kTrayId;
    nid.uFlags = NIF_MESSAGE | NIF_ICON | NIF_TIP | NIF_SHOWTIP;
    nid.uCallbackMessage = WM_TRAY;
    nid.hIcon = load_icon(IDI_TRAY_IDLE);
    wcsncpy_s(nid.szTip, kAppName, _TRUNCATE);
    Shell_NotifyIconW(NIM_ADD, &nid);
    nid.uVersion = NOTIFYICON_VERSION_4;
    Shell_NotifyIconW(NIM_SETVERSION, &nid);
    if (nid.hIcon) DestroyIcon(nid.hIcon);
    update_tray(true);
}

void remove_tray_icon() {
    NOTIFYICONDATAW nid{sizeof(nid)};
    nid.hWnd = g.hwnd;
    nid.uID = kTrayId;
    Shell_NotifyIconW(NIM_DELETE, &nid);
}

void append(HMENU m, UINT flags, UINT_PTR id, const std::wstring &text) {
    AppendMenuW(m, MF_STRING | flags, id, text.c_str());
}

void show_menu(POINT pt) {
    const auto st = g.streamer.status();
    const State state = current_state(st);
    HMENU menu = CreatePopupMenu();

    // Status, then the connected phones.
    append(menu, MF_GRAYED, 0, L"PocketSound: " + status_text(st, state));
    for (const auto &c : st.clients) {
        append(menu, MF_GRAYED, 0,
               L"    Phone " + widen(c.ip) + L"  (buffer " + std::to_wstring(c.buffer_ms) + L" ms)");
    }
    if (state == State::Idle) {
        std::wstring hint = L"    Open PocketSound on your phone, on the same Wi-Fi";
        append(menu, MF_GRAYED, 0, hint);
    }
    AppendMenuW(menu, MF_SEPARATOR, 0, nullptr);

    if (state == State::Error) append(menu, 0, CMD_RETRY, L"&Try again");
    else append(menu, 0, CMD_PAUSE, g.paused ? L"&Resume streaming" : L"&Pause streaming");

    HMENU quality = CreatePopupMenu();
    for (int i = 0; i < static_cast<int>(std::size(kBitrates)); ++i) {
        std::wstring label = std::to_wstring(kBitrates[i]) + L" kbps";
        if (kBitrates[i] == 320) label += L" (best)";
        append(quality, MFT_RADIOCHECK | (g.settings.bitrate_kbps == static_cast<DWORD>(kBitrates[i]) ? MF_CHECKED : 0),
               CMD_BITRATE_BASE + i, label);
    }
    AppendMenuW(menu, MF_POPUP, reinterpret_cast<UINT_PTR>(quality), L"&Quality");

    HMENU frames = CreatePopupMenu();
    for (int i = 0; i < static_cast<int>(std::size(kFrames)); ++i) {
        append(frames, MFT_RADIOCHECK | (g.settings.frame_samples == static_cast<DWORD>(kFrames[i].samples) ? MF_CHECKED : 0),
               CMD_FRAME_BASE + i, kFrames[i].label);
    }
    AppendMenuW(menu, MF_POPUP, reinterpret_cast<UINT_PTR>(frames), L"&Packet size");

    append(menu, g.settings.redundancy ? MF_CHECKED : 0, CMD_REDUNDANCY, L"Send &backup copies (recovers lost packets)");
    AppendMenuW(menu, MF_SEPARATOR, 0, nullptr);
    append(menu, autostart_enabled() ? MF_CHECKED : 0, CMD_AUTOSTART, L"Start with &Windows");
    append(menu, 0, CMD_FIREWALL, L"Phone can't find this PC?");
    append(menu, 0, CMD_OPEN_LOG, L"Open &log");
    append(menu, 0, CMD_ABOUT, L"&About PocketSound");
    AppendMenuW(menu, MF_SEPARATOR, 0, nullptr);
    append(menu, 0, CMD_QUIT, L"&Quit");

    // Required so the menu closes when the user clicks elsewhere.
    SetForegroundWindow(g.hwnd);
    TrackPopupMenuEx(menu, TPM_RIGHTBUTTON | TPM_BOTTOMALIGN | GetSystemMetrics(SM_MENUDROPALIGNMENT),
                     pt.x, pt.y, g.hwnd, nullptr);
    PostMessageW(g.hwnd, WM_NULL, 0, 0);
    DestroyMenu(menu);  // also destroys the submenus
}

void show_firewall_help() {
    const wchar_t *text =
        L"If your phone doesn't list this PC:\n\n"
        L"1. Connect the phone to the same Wi-Fi network as this PC.\n"
        L"2. Allow PocketSound through Windows Firewall on private networks. Windows usually asks "
        L"the first time; if you chose \"Cancel\", allow it in the firewall settings.\n"
        L"3. Make sure the Wi-Fi network is set to \"Private\" in Windows, not \"Public\".\n"
        L"4. Some routers block devices from seeing each other (\"AP isolation\" or guest networks).\n\n"
        L"You can also type this PC's IP address in the app (Home > Enter address).\n\n"
        L"Open the Windows Firewall app list now?";
    if (MessageBoxW(g.hwnd, text, L"PocketSound: phone can't find this PC", MB_YESNO | MB_ICONINFORMATION) == IDYES) {
        ShellExecuteW(nullptr, L"open", L"control.exe", L"/name Microsoft.WindowsFirewall /page pageConfigureApps",
                      nullptr, SW_SHOWNORMAL);
    }
}

void show_about() {
    const std::wstring text =
        L"PocketSound " + widen(POCKETSOUND_VERSION_STR) +
        L"\nYour PC's sound on your phone, with low latency over Wi-Fi.\n\n"
        L"MIT licence. Based on Zenith Audio by Mohd Uwais Ghosi (MIT).\n"
        L"Uses Opus (BSD licence).\n\n"
        L"Open the project page?";
    if (MessageBoxW(g.hwnd, text.c_str(), L"About PocketSound", MB_YESNO | MB_ICONINFORMATION) == IDYES)
        ShellExecuteW(nullptr, L"open", kRepoUrl, nullptr, nullptr, SW_SHOWNORMAL);
}

void on_command(UINT id) {
    if (id >= CMD_BITRATE_BASE && id < CMD_BITRATE_BASE + std::size(kBitrates)) {
        g.settings.bitrate_kbps = static_cast<DWORD>(kBitrates[id - CMD_BITRATE_BASE]);
        save_settings(g.settings);
        g.streamer.set_bitrate_kbps(static_cast<int>(g.settings.bitrate_kbps));
        return;
    }
    if (id >= CMD_FRAME_BASE && id < CMD_FRAME_BASE + std::size(kFrames)) {
        g.settings.frame_samples = static_cast<DWORD>(kFrames[id - CMD_FRAME_BASE].samples);
        save_settings(g.settings);
        if (!g.paused) start_streaming();  // frame size needs a restart; phones reconnect by themselves
        update_tray(true);
        return;
    }
    switch (id) {
        case CMD_PAUSE:
            if (g.paused) start_streaming();
            else { g.paused = true; g.streamer.stop(); }
            update_tray(true);
            break;
        case CMD_RETRY:
            start_streaming();
            update_tray(true);
            break;
        case CMD_REDUNDANCY:
            g.settings.redundancy = g.settings.redundancy ? 0 : 1;
            save_settings(g.settings);
            g.streamer.set_redundancy(g.settings.redundancy != 0);
            break;
        case CMD_AUTOSTART:
            set_autostart(!autostart_enabled());
            break;
        case CMD_OPEN_LOG:
            if (!g_log_path.empty()) ShellExecuteW(nullptr, L"open", g_log_path.c_str(), nullptr, nullptr, SW_SHOWNORMAL);
            break;
        case CMD_FIREWALL: show_firewall_help(); break;
        case CMD_ABOUT: show_about(); break;
        case CMD_QUIT: DestroyWindow(g.hwnd); break;
    }
}

LRESULT CALLBACK wnd_proc(HWND hwnd, UINT msg, WPARAM wp, LPARAM lp) {
    if (msg == g.taskbar_created && msg != 0) {  // Explorer restarted: put the icon back
        add_tray_icon();
        return 0;
    }
    switch (msg) {
        case WM_TRAY:
            switch (LOWORD(lp)) {
                case WM_CONTEXTMENU:
                case NIN_SELECT:
                case NIN_KEYSELECT:
                    show_menu(POINT{GET_X_LPARAM(wp), GET_Y_LPARAM(wp)});
                    return 0;
            }
            return 0;
        case WM_COMMAND:
            on_command(LOWORD(wp));
            return 0;
        case WM_TIMER:
            if (wp == kTimerStatus) update_tray(false);
            return 0;
        case WM_QUERYENDSESSION:
            return TRUE;
        case WM_ENDSESSION:
            if (wp) g.streamer.stop();
            return 0;
        case WM_DESTROY:
            KillTimer(hwnd, kTimerStatus);
            remove_tray_icon();
            PostQuitMessage(0);
            return 0;
    }
    return DefWindowProcW(hwnd, msg, wp, lp);
}

}  // namespace

int WINAPI wWinMain(HINSTANCE inst, HINSTANCE, PWSTR, int) {
    // One tray icon per user session.
    HANDLE single = CreateMutexW(nullptr, TRUE, L"Local\\PocketSoundTray");
    if (GetLastError() == ERROR_ALREADY_EXISTS) {
        MessageBoxW(nullptr, L"PocketSound is already running. Look for its icon in the notification area.",
                    kAppName, MB_OK | MB_ICONINFORMATION);
        return 0;
    }

    open_log();
    std::cout << "PocketSound " << POCKETSOUND_VERSION_STR << " (tray)\n";
    timeBeginPeriod(1);

    g.inst = inst;
    g.settings = load_settings();
    g.taskbar_created = RegisterWindowMessageW(L"TaskbarCreated");

    WNDCLASSEXW wc{sizeof(wc)};
    wc.lpfnWndProc = wnd_proc;
    wc.hInstance = inst;
    wc.lpszClassName = L"PocketSoundTrayWindow";
    wc.hIcon = LoadIconW(inst, MAKEINTRESOURCEW(IDI_APP_ICON));
    RegisterClassExW(&wc);
    // A hidden top-level window (not message-only, so it receives TaskbarCreated).
    g.hwnd = CreateWindowExW(0, wc.lpszClassName, kAppName, WS_OVERLAPPED, 0, 0, 0, 0,
                             nullptr, nullptr, inst, nullptr);
    if (!g.hwnd) return 1;

    start_streaming();
    add_tray_icon();
    SetTimer(g.hwnd, kTimerStatus, 1000, nullptr);

    if (!g.settings.first_run_done && g.streamer.running()) {
        notify_balloon(L"PocketSound is running",
                       L"Open PocketSound on your phone to connect. Right-click this icon for options.", false);
        g.settings.first_run_done = 1;
        save_settings(g.settings);
    }

    MSG msg;
    while (GetMessageW(&msg, nullptr, 0, 0) > 0) {
        TranslateMessage(&msg);
        DispatchMessageW(&msg);
    }

    g.streamer.stop();
    timeEndPeriod(1);
    std::cout << "Stopped.\n";
    if (single) CloseHandle(single);
    return 0;
}
