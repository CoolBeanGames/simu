"""Gets the source of the emulators inside Simu, changes the few lines Simu needs, and builds them.

    python tools/native.py                 everything a release needs (does nothing when it is all there already)
    python tools/native.py --abi x86_64    also for the Android emulator on a PC

Results go to app/src/main/jniLibs and app/src/main/assets/retroarch, which git ignores. The source stays in native/src, ignored too.
Every change to an emulator's own files is in EDITS below; Simu's own files for it are in native/<name>."""
import concurrent.futures, hashlib, os, pathlib, shutil, subprocess, sys, urllib.request, zipfile

ROOT = pathlib.Path(__file__).resolve().parent.parent
SRC, LIBS, ASSETS = ROOT / "native/src", ROOT / "app/src/main/jniLibs", ROOT / "app/src/main/assets/retroarch"
SDK = pathlib.Path(os.environ.get("ANDROID_HOME") or pathlib.Path(os.environ["LOCALAPPDATA"]) / "Android/Sdk")
NDK = SDK / "ndk/27.2.12479018"
RETROARCH = "v1.22.2"

# file, what is there, what it becomes. Each must be there exactly once, so a new version of RetroArch can't slip through unnoticed.
EDITS = [
    ("input/drivers/android_input.c", "ALooper_pollAll(settings", "ALooper_pollOnce(settings"),     # gone from today's NDK
    # Simu's keyboard takes the focus for a moment: the game is paused already, and the menu has to go on.
    ("input/drivers/android_input.c", "static void android_input_poll_main_cmd(void)\n{", "extern bool simu_holds(void);\nstatic void android_input_poll_main_cmd(void)\n{"),
    ("input/drivers/android_input.c", "      case APP_CMD_LOST_FOCUS:\n         {", "      case APP_CMD_LOST_FOCUS:\n         if (!simu_holds())\n         {"),
    # Android's Back opens the menu during a game and goes back in it. Some gamepads send the same key for Select: that stays a button.
    ("input/drivers/android_input.c", "static INLINE void android_input_poll_event_type_key(\n", "extern void simu_back(void);\nstatic INLINE void android_input_poll_event_type_key(\n"),
    ("input/drivers/android_input.c", "   int keysym   = keycode;\n\n   /* Handle 'duplicate' inputs", "   int keysym   = keycode;\n\n   if (keycode == AKEYCODE_BACK && (source & AINPUT_SOURCE_GAMEPAD) != AINPUT_SOURCE_GAMEPAD && (source & AINPUT_SOURCE_JOYSTICK) != AINPUT_SOURCE_JOYSTICK)\n   {\n      if (action == AKEY_EVENT_ACTION_DOWN && !AKeyEvent_getRepeatCount(event))\n         simu_back();\n      return;\n   }\n\n   /* Handle 'duplicate' inputs"),
    ("menu/menu_driver.h", "extern menu_ctx_driver_t menu_ctx_rgui;", "extern menu_ctx_driver_t menu_ctx_rgui;\nextern menu_ctx_driver_t menu_ctx_simu;"),
    ("menu/menu_driver.c", "const menu_ctx_driver_t *menu_ctx_drivers[] = {\n", "const menu_ctx_driver_t *menu_ctx_drivers[] = {\n   &menu_ctx_simu,\n"),
    ("runloop.c", "\nint runloop_iterate(void)\n{", "\nextern void simu_pump(void);\nint runloop_iterate(void)\n{"),
    ("runloop.c", "   switch ((enum runloop_state_enum)runloop_check_state(\n", "   simu_pump();\n\n   switch ((enum runloop_state_enum)runloop_check_state(\n"),
    ("runloop.c", "static enum runloop_state_enum runloop_check_state(\n", "extern enum menu_action simu_action(enum menu_action action);\nstatic enum runloop_state_enum runloop_check_state(\n"),
    ("runloop.c", "      else if (!menu_driver_iterate(menu_st, p_disp, anim_get_ptr(),\n               settings, action, current_time))",
                  "      else if (!menu_driver_iterate(menu_st, p_disp, anim_get_ptr(),\n               settings, simu_action(action), current_time))"),
    ("runloop.c", "\nvoid runloop_msg_queue_push(\n", "\nextern void simu_note(const char *text);\nvoid runloop_msg_queue_push(\n"),
    ("runloop.c", "      enum message_queue_icon icon,\n      enum message_queue_category category)\n{\n", "      enum message_queue_icon icon,\n      enum message_queue_category category)\n{\n   SIMU_NOTE(msg);\n"),
    ("runloop.c", "void runloop_task_msg_queue_push(retro_task_t *task, const char *msg,\n      unsigned prio, unsigned duration, bool flush)\n{\n",
                  "void runloop_task_msg_queue_push(retro_task_t *task, const char *msg,\n      unsigned prio, unsigned duration, bool flush)\n{\n   SIMU_NOTE(msg);\n"),
    # Videos of games (simu_rec.c): instead of RetroArch's recorder for sound alone. A picture that isn't needed isn't read back from the graphics chip.
    ("record/record_driver.c", "   &record_wav,\n", "   &record_simu,\n"),
    ("record/record_driver.c", "const record_driver_t *record_drivers[] = {\n", "extern const record_driver_t record_simu;\nconst record_driver_t *record_drivers[] = {\n"),
    ("gfx/video_driver.c", "   ffemu_data.is_dupe  = false;\n\n   if (video_st->record_gpu_buffer)\n", "   ffemu_data.is_dupe  = false;\n\n   if (video_st->record_gpu_buffer && !simu_rec_wants())\n      return;\n   if (video_st->record_gpu_buffer)\n"),
    ("gfx/video_driver.c", "void recording_dump_frame(\n", "extern bool simu_rec_wants(void);\nvoid recording_dump_frame(\n"),
    ("gfx/drivers/gl3.c", "static bool gl3_init_pbo_readback(gl3_t *gl)\n{", "extern bool simu_rec_chip(void), simu_rec_fresh(void);\nstatic bool gl3_init_pbo_readback(gl3_t *gl)\n{"),
    ("gfx/drivers/gl3.c", "   num_pixels = gl->vp.width * gl->vp.height;\n\n   if (gl->flags & GL3_FLAG_PBO_READBACK_ENABLE)\n", "   num_pixels = gl->vp.width * gl->vp.height;\n\n   if (simu_rec_fresh())\n   {\n      gl3_deinit_pbo_readback(gl);\n      memset(gl->pbo_readback_valid, 0, sizeof(gl->pbo_readback_valid));\n      gl->flags |= GL3_FLAG_PBO_READBACK_ENABLE;\n      if (gl3_init_pbo_readback(gl))\n         goto error;\n   }\n\n   if ((gl->flags & GL3_FLAG_PBO_READBACK_ENABLE) && simu_rec_chip())\n"),
    ("gfx/drivers/gl3.c", "   else if (gl->flags & GL3_FLAG_PBO_READBACK_ENABLE)\n", "   else if ((gl->flags & GL3_FLAG_PBO_READBACK_ENABLE) && simu_rec_chip())\n"),
    ("gfx/drivers/gl2.c", "static bool gl2_renderchain_read_viewport(\n", "extern bool simu_rec_chip(void), simu_rec_fresh(void);\nstatic bool gl2_init_pbo_readback(gl2_t *gl);\nstatic bool gl2_renderchain_read_viewport(\n"),
    ("gfx/drivers/gl2.c", "#ifdef HAVE_GL_ASYNC_READBACK\n   if (gl->flags & GL2_FLAG_PBO_READBACK_ENABLE)\n", "#ifdef HAVE_GL_ASYNC_READBACK\n   if (simu_rec_fresh())\n   {\n      if (gl->flags & GL2_FLAG_PBO_READBACK_ENABLE)\n         glDeleteBuffers(4, gl->pbo_readback);\n      memset(gl->pbo_readback_valid, 0, sizeof(gl->pbo_readback_valid));\n      gl->flags |= GL2_FLAG_PBO_READBACK_ENABLE;\n      if (gl2_init_pbo_readback(gl))\n         goto error;\n      gl->flags &= ~GL2_FLAG_PBO_READBACK_ENABLE;\n   }\n   if ((gl->flags & GL2_FLAG_PBO_READBACK_ENABLE) && simu_rec_chip())\n"),
    # Every line went to the same place.
    ("gfx/drivers/gl2.c", "                  (const void*)ptr,\n                  buffer,\n                  gl->vp.width);", "                  (const void*)(ptr + (size_t)y * gl->vp.width * 4),\n                  buffer + (size_t)y * gl->vp.width * 3,\n                  gl->vp.width);"),
    ("gfx/drivers/gl2.c", "   else if (gl->flags & GL2_FLAG_PBO_READBACK_ENABLE)\n", "   else if ((gl->flags & GL2_FLAG_PBO_READBACK_ENABLE) && simu_rec_chip())\n"),
    ("gfx/drivers/vulkan.c", "static bool vulkan_read_viewport(void *data, uint8_t *buffer, bool is_idle)\n{", "extern bool simu_rec_fresh(void);\nstatic bool vulkan_read_viewport(void *data, uint8_t *buffer, bool is_idle)\n{"),
    ("gfx/drivers/vulkan.c", "   if (vk->flags & VK_FLAG_READBACK_STREAMED)\n   {\n      const uint8_t *src     = NULL;", "   if (simu_rec_fresh())\n   {\n      scaler_ctx_gen_reset(&vk->readback.scaler_bgr);\n      scaler_ctx_gen_reset(&vk->readback.scaler_rgb);\n      vulkan_init_readback(vk, true);\n      return false;\n   }\n   if ((vk->flags & VK_FLAG_READBACK_STREAMED) && simu_rec_chip())\n   {\n      const uint8_t *src     = NULL;"),
    # A screenshot leaves the memory mapped, and it must not be mapped twice.
    ("gfx/drivers/vulkan.c", "         vkMapMemory(vk->context->device, staging->memory,\n               staging->offset, staging->size, 0, (void**)&src);\n", "         if (!staging->mapped)\n         {\n            VK_MAP_PERSISTENT_TEXTURE(vk->context->device, staging);\n         }\n         if (!(src = (const uint8_t*)staging->mapped))\n            return false;\n"),
    ("gfx/drivers/vulkan.c", "         scaler_ctx_scale_direct(ctx, buffer, src);\n\n         vkUnmapMemory(vk->context->device, staging->memory);\n", "         scaler_ctx_scale_direct(ctx, buffer, src);\n"),
    ("gfx/drivers/vulkan.c", "            || (vk->flags & VK_FLAG_READBACK_STREAMED))\n", "            || ((vk->flags & VK_FLAG_READBACK_STREAMED) && simu_rec_chip()))\n"),
    ("gfx/drivers/vulkan.c", "static void vulkan_init_readback(vk_t *vk, bool video_gpu_record)\n{", "extern bool simu_rec_chip(void);\nstatic void vulkan_init_readback(vk_t *vk, bool video_gpu_record)\n{"),
    # A memory card in slot 1 or 2 of a PS1 (Cards.kt).
    ("runloop.c", "static void runloop_path_init_savefile_internal(runloop_state_t *runloop_st)\n{\n", "extern void simu_savefile(char *path, size_t size);\nstatic void runloop_path_init_savefile_internal(runloop_state_t *runloop_st)\n{\n   simu_savefile(runloop_st->name.savefile, sizeof(runloop_st->name.savefile));\n"),
    ("runloop.c", "         *(const char**)data = runloop_st->savefile_dir;\n", "         *(const char**)data = simu_save_dir(runloop_st->savefile_dir);\n"),
    ("runloop.c", "               var->value = core_option_manager_get_val(\n                     runloop_st->core_options, opt_idx);\n", "               var->value = simu_option(var->key, core_option_manager_get_val(\n                     runloop_st->core_options, opt_idx));\n"),
    ("runloop.c", "\nbool runloop_environment_cb(unsigned cmd, void *data)\n{", "\nextern const char *simu_save_dir(const char *dir);\nextern const char *simu_option(const char *key, const char *value);\nbool runloop_environment_cb(unsigned cmd, void *data)\n{"),
    ("pkg/android/phoenix-common/jni/Android.mk", "$(RARCH_DIR)/griffin/griffin_cpp.cpp\n", "$(RARCH_DIR)/griffin/griffin_cpp.cpp \\\n\t\t\t\t\t\t\t$(RARCH_DIR)/simu.c \\\n\t\t\t\t\t\t\t$(RARCH_DIR)/simu_rec.c\n"),
    ("pkg/android/phoenix-common/jni/Android.mk", "LOCAL_C_INCLUDES := \\\n", "LOCAL_C_INCLUDES := $(LOCAL_PATH)/$(RARCH_DIR) \\\n"),
    # RetroAchievements wants every emulator to go by its own name, and counts hardcore only for those it has approved. So Simu has no hardcore mode yet.
    ("cheevos/cheevos_client.c", "void rcheevos_get_user_agent(rcheevos_locals_t *locals,", "extern const char *simu_agent(void);\nvoid rcheevos_get_user_agent(rcheevos_locals_t *locals,"),
    ("cheevos/cheevos_client.c", '"RetroArch/%s (%s %d.%d)", PACKAGE_VERSION, tmp', '"%s (%s %d.%d)", simu_agent(), tmp'),
    ("cheevos/cheevos_client.c", '"RetroArch/%s", PACKAGE_VERSION', '"%s", simu_agent()'),
    ("menu/menu_displaylist.c", "               {MENU_ENUM_LABEL_CHEEVOS_HARDCORE_MODE_ENABLE,                          PARSE_ONLY_BOOL,   false  },\n", ""),
    # Simu celebrates a completed game itself, and can ask for the checksum of a game that isn't running.
    ("cheevos/cheevos.c", "      rcheevos_show_mastery_placard();\n", "      {\n         const rc_client_game_t *game = rc_client_get_game_info(client);\n         if (game)\n            simu_complete(game->id, game->title);\n      }\n"),
    ("cheevos/cheevos.c", "static void rcheevos_client_event_handler(const rc_client_event_t* event, rc_client_t* client)\n", "extern void simu_complete(unsigned id, const char *title);\nstatic void rcheevos_client_event_handler(const rc_client_event_t* event, rc_client_t* client)\n"),
    # Simu posts what was earned in a sitting, with a picture of each moment.
    ("cheevos/cheevos.c", "static void rcheevos_award_achievement(const rc_client_achievement_t* cheevo)\n{", "extern void simu_won(unsigned id, const char *title, const char *game);\nstatic void rcheevos_award_achievement(const rc_client_achievement_t* cheevo)\n{"),
    ("cheevos/cheevos.c", "   if (!cheevo)\n      return;\n\n   /* Show the on screen message. */\n   if (settings->bools.cheevos_visibility_unlock)\n", "   if (!cheevo)\n      return;\n\n   {\n      const rc_client_game_t *game = rc_client_get_game_info(rcheevos_locals.client);\n      simu_won(cheevo->id, cheevo->title, game ? game->title : \"\");\n   }\n   /* Show the on screen message. */\n   if (settings->bools.cheevos_visibility_unlock)\n"),
    # Simu says itself that a screenshot was taken, in its own look.
    ("tasks/task_screenshot.c", "static void task_screenshot_handler(retro_task_t *task)\n{", "extern void simu_shot(const char *file);\nstatic void task_screenshot_handler(retro_task_t *task)\n{"),
    ("tasks/task_screenshot.c", "   /* Push screenshot to image history playlist */\n", "   if (!(state->flags & SS_TASK_FLAG_SILENCE))\n      simu_shot(ret ? state->filename : \"\");\n\n   /* Push screenshot to image history playlist */\n"),
    ("tasks/task_screenshot.c", "   if (    !(state->flags & SS_TASK_FLAG_SILENCE)\n         && (state->flags & SS_TASK_FLAG_WIDGETS_READY))\n", "   if (false)\n"),
    ("tasks/task_screenshot.c", "         if (!savestate & settings->bools.notification_show_screenshot)\n", "         if (false)\n"),
    ("cheevos/cheevos.c", "/* end hooks */\n", "void simu_hash_hooks(void) { rc_hash_reset_cdreader_hooks(); }\n\n/* end hooks */\n"),
    ("runloop.c", "   input_driver_collect_system_input(input_st, settings, &current_bits);\n", "   input_driver_collect_system_input(input_st, settings, &current_bits);\n   if (simu_buttons(&current_bits))\n      BIT256_SET(current_bits, RARCH_MENU_TOGGLE);\n"),
    ("runloop.c", "extern enum menu_action simu_action(enum menu_action action);\nstatic enum", "extern bool simu_buttons(const input_bits_t *held);\nextern enum menu_action simu_action(enum menu_action action);\nstatic enum"),
    # Simu's button setups: the one for a game goes before everything, the one for a console before RetroArch's own for a folder or core.
    ("configuration.c", "\nbool config_load_remap(const char *directory_input_remapping,", "\nextern bool simu_remap(int which);\nbool config_load_remap(const char *directory_input_remapping,"),
    ("configuration.c", "      /* If a game remap file exists, load it. */\n", "      if (simu_remap(0))\n         return true;\n      /* If a game remap file exists, load it. */\n"),
    ("configuration.c", "      /* If a content-dir remap file exists, load it. */\n", "      if (simu_remap(1))\n         return true;\n      /* If a content-dir remap file exists, load it. */\n"),
    # Simu stays in landscape, so nothing offers to turn the screen (RetroActivity refuses it too). Turning the picture of a game still works.
    ("menu/menu_displaylist.c", "            if (video_display_server_can_set_screen_orientation())\n", "            if (false)\n"),
    # 16 KB pages: newer devices load nothing else.
    ("pkg/android/phoenix-common/jni/Android.mk", "LOCAL_LDLIBS += -lOpenSLES -lz\n", "LOCAL_LDLIBS += -lOpenSLES -lz\nLOCAL_LDFLAGS += -Wl,-z,max-page-size=16384\n"),
]
# What RetroArch needs from its download server before it can start: names of cores, gamepads, touch controls. The rest it gets by itself.
PACKS = {"info": None, "autoconfig": ("android/",), "overlays": ("gamepads/neo-retropad/", "gamepads/neo-retropad.cfg", "gamepads/flat/", "gamepads/flat.cfg")}


def run(*cmd, cwd=None, log=None):
    done = subprocess.run([str(c) for c in cmd], cwd=cwd, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, encoding="utf-8", errors="replace")
    if log: log.write_text(done.stdout, encoding="utf-8")
    if done.returncode:
        bad = [i for i, l in enumerate(done.stdout.splitlines()) if "error" in l.lower()]
        lines = done.stdout.splitlines()
        sys.exit("\n".join(sum((lines[i:i + 4] for i in bad[:12]), []) or lines[-30:]) + f"\nFailed: {' '.join(map(str, cmd))[:200]}")
    return done.stdout


def stamp(*parts):
    h = hashlib.sha256()
    for p in parts: h.update(p.read_bytes() if isinstance(p, pathlib.Path) else repr(p).encode())
    return h.hexdigest()


def retroarch(abis):
    src, own = SRC / "retroarch", sorted((ROOT / "native/retroarch").glob("*.c"))
    want = stamp(RETROARCH, EDITS, *own)
    todo = [a for a in abis if not (f := LIBS / a / "retroarch.stamp").exists() or f.read_text() != want or not (LIBS / a / "libretroarch-activity.so").exists()]
    if not todo: return print("RetroArch: up to date")
    if not (src / ".git").exists():
        print("RetroArch: getting the source", flush=True)
        SRC.mkdir(parents=True, exist_ok=True)
        run("git", "-c", "core.autocrlf=false", "-c", "core.longpaths=true", "clone", "-q", "--depth", "1", "-b", RETROARCH, "https://github.com/libretro/RetroArch.git", src)
        run("git", "config", "core.autocrlf", "false", cwd=src)
    # Only files whose text changes are written, so what didn't change isn't compiled again.
    texts = {}
    for name, old, new in EDITS:
        t = texts.get(name) or run("git", "show", f"HEAD:{name}", cwd=src).replace("\r\n", "\n")
        if t.count(old) != 1: sys.exit(f"{name}: expected once, found {t.count(old)} times:\n{old}")
        texts[name] = t.replace(old, new)
    texts["runloop.c"] = "extern void simu_note(const char *text);\n#define SIMU_NOTE(msg) simu_note(msg)\n" + texts["runloop.c"]
    for f in own: texts[f.name] = f.read_text(encoding="utf-8")
    for name, t in texts.items():
        f = src / name
        if not f.exists() or f.read_bytes() != t.encode(): f.write_bytes(t.encode())
    # -g0: what goes into the app has no debug information anyway, and the largest file needs gigabytes less memory without it.
    jni = src / "pkg/android/phoenix-common"
    for a in todo:
        print(f"RetroArch: building for {a}", flush=True)
        run(NDK / "ndk-build.cmd", f"-j{os.environ.get('JOBS', 3)}", "NDK_PROJECT_PATH=.", "APP_BUILD_SCRIPT=jni/Android.mk", "NDK_APPLICATION_MK=jni/Application.mk",
            f"APP_ABI={a}", "APP_PLATFORM=android-26", "APP_CFLAGS=-g0", cwd=jni, log=SRC / f"retroarch-{a}.log")
        (LIBS / a).mkdir(parents=True, exist_ok=True)
        shutil.copy(jni / f"libs/{a}/libretroarch-activity.so", LIBS / a)
        (LIBS / a / "retroarch.stamp").write_text(want)


def packs():
    def get(name):
        to = ASSETS / f"{name}.zip"
        if to.exists(): return
        raw = SRC / f"{name}.zip"
        raw.parent.mkdir(parents=True, exist_ok=True)
        if not raw.exists():
            q = urllib.request.Request(f"https://buildbot.libretro.com/assets/frontend/{name}.zip", headers={"User-Agent": "simu-build"})
            with urllib.request.urlopen(q, timeout=60) as r: data = r.read()
            raw.write_bytes(data)
        ASSETS.mkdir(parents=True, exist_ok=True)
        keep = PACKS[name]
        with zipfile.ZipFile(raw) as z, zipfile.ZipFile(to, "w", zipfile.ZIP_DEFLATED, compresslevel=9) as out:
            names = [n for n in z.namelist() if not n.endswith("/") and (keep is None or n.startswith(keep))]
            if not names: sys.exit(f"{name}.zip has nothing of {keep}")
            for n in names: out.writestr(zipfile.ZipInfo(n, (2020, 1, 1, 0, 0, 0)), z.read(n), zipfile.ZIP_DEFLATED)
        print(f"{name}: {len(names)} files, {to.stat().st_size // 1024} KB")
    with concurrent.futures.ThreadPoolExecutor(3) as ex: list(ex.map(get, PACKS))


if __name__ == "__main__":
    extra = [sys.argv[i + 1] for i, a in enumerate(sys.argv) if a == "--abi"]
    packs()
    retroarch(["arm64-v8a", *extra])
