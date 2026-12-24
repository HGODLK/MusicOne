#include <jni.h>
#include <chrono>
#include <cstdlib>
#include <cstring>
#include <string>
#include "Luau/Compiler.h"
#include "lua.h"
#include "lualib.h"

namespace {
using Clock = std::chrono::steady_clock;
// 只回传行号。脚本自定义错误可能含有歌词、设置或控制字符。
thread_local int errorLine = 0;
int sourceLine(const char* msg) {
    if (!msg) return 0;
    for (const char* p = msg; *p; ++p) {
        if (*p != ':' || p[1] < '0' || p[1] > '9') continue;
        int n = 0;
        for (++p; *p >= '0' && *p <= '9'; ++p) {
            if (n > 1000000) return 0;
            n = n * 10 + *p - '0';
        }
        return *p == ':' ? n : 0;
    }
    return 0;
}
struct Machine {
    size_t used = 0;
    lua_State* vm = nullptr;
    Clock::time_point deadline;
    std::string output;
    int lines = 0;
    ~Machine() { if (vm) lua_close(vm); }
};
void* budget(void* data, void* ptr, size_t old, size_t size) {
    auto& m = *static_cast<Machine*>(data);
    const size_t base = m.used - (ptr ? old : 0);
    if (!size) { free(ptr); m.used = base; return nullptr; }
    if (size > 12 * 1024 * 1024 - base) return nullptr;
    void* p = realloc(ptr, size);
    if (p) m.used = base + size;
    return p;
}
Machine& current(lua_State* L) { return *static_cast<Machine*>(lua_callbacks(L)->userdata); }
void interrupt(lua_State* L, int gc) {
    if (gc < 0 && Clock::now() > current(L).deadline) luaL_error(L, "timeout");
}
int emit(lua_State* L) {
    auto& m = current(L);
    int n = lua_gettop(L);
    if (++m.lines > 128 || n < 1 || n > 10) luaL_error(L, "commands");
    std::string line;
    for (int i = 1; i <= n; ++i) {
        size_t len = 0;
        auto p = luaL_checklstring(L, i, &len);
        if (len > 2048 || memchr(p, '\t', len) || memchr(p, '\n', len) || memchr(p, 0, len))
            luaL_error(L, "field");
        if (i > 1) line += '\t';
        line.append(p, len);
    }
    if (m.output.size() + line.size() >= 32768) luaL_error(L, "limit");
    m.output += line;
    m.output += '\n';
    return 0;
}
std::string input(JNIEnv* env, jbyteArray a) {
    std::string s(env->GetArrayLength(a), 0);
    env->GetByteArrayRegion(a, 0, s.size(), reinterpret_cast<jbyte*>(s.data()));
    return s;
}
}
extern "C" JNIEXPORT jlong JNICALL Java_com_musicone_playerstyle_ScriptVm_start(JNIEnv* e, jobject, jbyteArray source) {
    errorLine = 0;
    Machine* m = new Machine();
    try {
        auto bytecode = Luau::compile(input(e, source));
        auto L = m->vm = lua_newstate(budget, m);
        if (!L || bytecode.empty() || bytecode[0] == 0) {
            if (bytecode.size() > 1 && bytecode[0] == 0) errorLine = sourceLine(bytecode.c_str() + 1);
            delete m;
            return 0;
        }
        luaL_openlibs(L);
        for (auto key : {"os","debug","getfenv","setfenv","collectgarbage","gcinfo","newproxy","print","require","loadstring","coroutine","buffer"}) {
            lua_pushnil(L); lua_setglobal(L, key);
        }
        lua_pushcfunction(L, emit, "emit"); lua_setglobal(L, "emit");
        luaL_sandbox(L);
        lua_callbacks(L)->userdata = m;
        lua_callbacks(L)->interrupt = interrupt;
        m->deadline = Clock::now() + std::chrono::milliseconds(40);
        if (!luau_load(L, "main", bytecode.data(), bytecode.size(), 0) && !lua_pcall(L, 0, 1, 0) && lua_isfunction(L, -1))
            return reinterpret_cast<jlong>(m);
        if (lua_type(L, -1) == LUA_TSTRING) errorLine = sourceLine(lua_tostring(L, -1));
    } catch (...) {}
    delete m;
    return 0;
}
extern "C" JNIEXPORT jbyteArray JNICALL Java_com_musicone_playerstyle_ScriptVm_step(JNIEnv* e, jobject, jlong handle, jbyteArray data) {
    errorLine = 0;
    auto& m = *reinterpret_cast<Machine*>(handle);
    try {
        auto L = m.vm;
        auto event = input(e, data);
        m.deadline = Clock::now() + std::chrono::milliseconds(10);
        m.output.clear(); m.lines = 0;
        lua_pushvalue(L, 1);
        lua_pushlstring(L, event.data(), event.size());
        if (lua_pcall(L, 1, 0, 0)) {
            if (lua_type(L, -1) == LUA_TSTRING) errorLine = sourceLine(lua_tostring(L, -1));
            return nullptr;
        }
        if (Clock::now() > m.deadline) return nullptr;
        auto result = e->NewByteArray(m.output.size());
        if (result) e->SetByteArrayRegion(result, 0, m.output.size(), reinterpret_cast<const jbyte*>(m.output.data()));
        return result;
    } catch (...) { return nullptr; }
}
extern "C" JNIEXPORT void JNICALL Java_com_musicone_playerstyle_ScriptVm_stop(JNIEnv*, jobject, jlong handle) {
    delete reinterpret_cast<Machine*>(handle);
}
extern "C" JNIEXPORT jint JNICALL Java_com_musicone_playerstyle_ScriptVm_errorLine(JNIEnv*, jobject) {
    return errorLine;
}
