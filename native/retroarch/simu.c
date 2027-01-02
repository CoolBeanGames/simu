/* Simu's menu for RetroArch: it draws nothing. It hands the page RetroArch is on to the app, which draws it over the game,
 * and takes back what was chosen there. RetroArch still builds every list, reads the gamepad and does the work.
 *
 * This file is part of Simu. It is free software under the GNU General Public License, version 3 or later, like RetroArch.
 *
 * Everything here runs on RetroArch's own thread, except the functions at the end, which the app calls. A lock is between them. */

#include <jni.h>
#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

#include <file/file_path.h>
#include <lists/file_list.h>
#include <string/stdstring.h>
#include <features/features_cpu.h>

#include "menu/menu_driver.h"
#include "menu/menu_entries.h"
#include "menu/menu_input.h"
#include "input/input_driver.h"
#include "input/input_remapping.h"
#include "cheevos/cheevos_rvz.h"
#include "deps/rcheevos/include/rc_hash.h"
#include "configuration.h"
#include "command.h"
#include "content.h"
#include "msg_hash.h"
#include "paths.h"
#include "retroarch.h"
#include "runloop.h"
#include "gfx/video_driver.h"
#include "tasks/tasks_internal.h"

/* What the app can ask for. The same numbers are in Retro.kt. */
enum { DO_ACTION, DO_SELECT, DO_TEXT, DO_CANCEL_TEXT, DO_TOGGLE, DO_OPEN, DO_QUIT };
/* Rows around the selection that are sent along; some lists have thousands. */
#define ROWS 60
/* How long Select has to be held for the app to show what the buttons do. */
#define HOLD_US 350000
/* RetroAchievements has its own warnings above this number: no achievements of a game. */
#define NOT_OF_A_GAME 101000000
/* Achievements of one sitting that get a picture. */
#define WON_PICTURES 16

typedef struct { int what, arg; char *text; } job_t;

static pthread_mutex_t lock = PTHREAD_MUTEX_INITIALIZER;
static job_t jobs[32];
static int job_first, job_count;
static char *page;             /* the newest page, as JSON */
static size_t page_len;
static int page_no;
static int holding;            /* a window of the app has the focus: not a reason to stop */
static int shots;              /* screenshots since the start; the file of the newest, empty when it failed */
static char shot_file[PATH_MAX_LENGTH];

/* Only on RetroArch's thread. */
static char message[8192], note[512];
static retro_time_t note_until, next_look;
static bool dirty = true, was_alive;
static enum menu_action pending = MENU_ACTION_NOOP;
static char way[512];          /* labels still to be opened, with slashes between them */
static int patience, bottom = 1;
static bool back;
static retro_time_t select_since;    /* 0: not held */
static bool select_held;             /* long enough, during a game */
static int diamonds;                 /* games completed since the start; the newest one: */
static unsigned diamond_id;
static char diamond_title[256];
typedef struct { unsigned id; char title[256], game[256], file[512]; } won_t;
static won_t *wins;                  /* achievements earned since the start */
static int win_count;
static uint32_t shot_mask;           /* the buttons that take a screenshot together, by RetroPad's numbers; 0: none */
static bool shot_done;               /* this press has taken one already */
static uint32_t rec_mask;            /* the same for starting and stopping a video (simu_rec.c) */
static bool rec_done;
static uint32_t menu_mask;           /* for opening and closing the menu */
static bool menu_done;
static uint32_t states_mask;         /* for going straight to the save states */
static bool states_done;
static int rec_fails;                /* how often that didn't work */
extern bool simu_rec_on(void), simu_rec_toggle(void);
extern int simu_rec_session(void);
extern void simu_rec_look(void);
static char won_dir[PATH_MAX_LENGTH];/* where pictures of achievements go; empty: none are taken */

/* ---- Writing JSON ---- */

typedef struct { char *s; size_t n, room; } buf_t;

static void put(buf_t *b, const char *s, size_t n)
{
   if (b->n + n + 1 > b->room)
   {
      size_t room = (b->n + n + 1) * 2;
      char *more  = (char*)realloc(b->s, room);
      if (!more)
         return;
      b->s    = more;
      b->room = room;
   }
   memcpy(b->s + b->n, s, n);
   b->n      += n;
   b->s[b->n] = '\0';
}
static void lit(buf_t *b, const char *s) { put(b, s, strlen(s)); }
static void num(buf_t *b, const char *key, long v)
{
   char t[96];
   snprintf(t, sizeof(t), "\"%s\":%ld,", key, v);
   lit(b, t);
}
static void item(buf_t *b, const char *s)
{
   lit(b, "\"");
   for (; s && *s; s++)
   {
      unsigned char c = (unsigned char)*s;
      if (c == '"' || c == '\\') { char e[2] = { '\\', (char)c }; put(b, e, 2); }
      else if (c == '\n') lit(b, "\\n");
      else if (c < 32) lit(b, " ");
      else put(b, s, 1);
   }
   lit(b, "\",");
}
static void str(buf_t *b, const char *key, const char *s)
{
   lit(b, "\""); lit(b, key); lit(b, "\":");
   item(b, s);
}
static void close_with(buf_t *b, char c)
{
   if (b->n && b->s[b->n - 1] == ',')
      b->n--;
   put(b, &c, 1);
}

/* ---- The page ---- */

static file_list_t *rows(void)  { menu_list_t *l = menu_state_get_ptr()->entries.list; return MENU_LIST_GET_SELECTION(l, 0); }
static file_list_t *stack(void) { menu_list_t *l = menu_state_get_ptr()->entries.list; return MENU_LIST_GET(l, 0); }
static const char *top(void)    { file_list_t *s = stack(); return s && s->size && s->list[s->size - 1].label ? s->list[s->size - 1].label : ""; }
static int depth(void)          { file_list_t *s = stack(); return s ? (int)s->size : 0; }
static bool alive(void)         { return (menu_state_get_ptr()->flags & MENU_ST_FLAG_ALIVE) != 0; }
/* A game, not the empty core that RetroArch runs behind its menu. */
static bool playing(void)       { return (runloop_state_get_ptr()->flags & RUNLOOP_FLAG_CORE_RUNNING) && !string_is_empty(path_get(RARCH_PATH_CONTENT)); }
static bool quick(void)         { return playing() && string_is_equal(top(), msg_hash_to_str(MENU_ENUM_LABEL_CONTENT_SETTINGS)); }

/* The save state a row is about: its slot, -1 for the automatic one, -2 for none. In the list of slots every row is one. */
static int slot_of(const char *label, size_t i, bool *list)
{
   *list = label && string_to_unsigned(label) == MENU_ENUM_LABEL_STATE_SLOT;
   if (*list)
      return (int)i - 1;
   if (label && (  string_is_equal(label, msg_hash_to_str(MENU_ENUM_LABEL_STATE_SLOT))
                || string_is_equal(label, msg_hash_to_str(MENU_ENUM_LABEL_SAVE_STATE))
                || string_is_equal(label, msg_hash_to_str(MENU_ENUM_LABEL_LOAD_STATE))))
      return config_get_ptr()->ints.state_slot;
   return -2;
}

static void build(buf_t *b, retro_time_t now)
{
   struct menu_state *st = menu_state_get_ptr();
   lit(b, "{");
   num(b, "alive", alive());
   num(b, "game", playing());
   if (playing())
   {
      /* What the core calls the buttons of its console, in RetroArch's order. Empty for those it doesn't use. */
      rarch_system_info_t *sys = &runloop_state_get_ptr()->system;
      size_t i;
      lit(b, "\"pad\":[");
      for (i = 0; i < RARCH_FIRST_CUSTOM_BIND + 8; i++)
         item(b, sys->input_desc_btn[0][i]);
      close_with(b, ']');
      lit(b, ",");
   }
   if (alive() && !*way)
   {
      char title[512];
      size_t i, from, to;
      file_list_t *l = rows();
      size_t n       = l ? l->size : 0;
      size_t sel     = st->selection_ptr;
      title[0]       = '\0';
      menu_entries_get_title(title, sizeof(title));
      str(b, "title", title);
      str(b, "label", top());
      num(b, "quick", quick());
      num(b, "depth", depth());
      num(b, "bottom", bottom);
      num(b, "size", (long)n);
      num(b, "sel", (long)sel);
      if (playing() && sel < n)
      {
         bool list;
         int slot = slot_of(l->list[sel].label, sel, &list);
         if (slot > -2)
         {
            /* The app looks for the files itself: they are written a moment after the menu asked for them. */
            str(b, "states", runloop_state_get_ptr()->name.savestate);
            num(b, "slot", slot);
            num(b, "slots", list);
         }
      }
      from = sel > ROWS ? sel - ROWS : 0;
      to   = sel + ROWS < n ? sel + ROWS : n;
      num(b, "from", (long)from);
      lit(b, "\"rows\":[");
      for (i = from; i < to; i++)
      {
         menu_entry_t e;
         MENU_ENTRY_INITIALIZE(e);
         e.flags |= MENU_ENTRY_FLAG_PATH_ENABLED | MENU_ENTRY_FLAG_LABEL_ENABLED | MENU_ENTRY_FLAG_RICH_LABEL_ENABLED
                  | MENU_ENTRY_FLAG_VALUE_ENABLED | MENU_ENTRY_FLAG_SUBLABEL_ENABLED;
         menu_entry_get(&e, 0, i, NULL, true);
         lit(b, "{");
         str(b, "t", *e.rich_label ? e.rich_label : e.path);
         str(b, "s", e.sublabel);
         str(b, "v", e.enum_idx == MENU_ENUM_LABEL_CHEEVOS_PASSWORD ? e.password_value : e.value);
         str(b, "l", e.label);
         num(b, "k", e.setting_type);
         num(b, "c", (e.flags & MENU_ENTRY_FLAG_CHECKED) != 0);
         close_with(b, '}');
         lit(b, ",");
      }
      close_with(b, ']');
      lit(b, ",");
      str(b, "message", message);
      if (menu_input_dialog_get_display_kb())
      {
         const char *what = st->input_dialog_kb_label_setting;
         str(b, "ask", st->input_dialog_kb_label);
         str(b, "typed", menu_input_dialog_get_buffer());
         num(b, "secret", strstr(what, "password") != NULL);
      }
   }
   else if (*way)
      num(b, "opening", 1);
   if (now < note_until)
      str(b, "note", note);
   if (diamonds)
   {
      num(b, "diamond", diamonds);
      num(b, "diamondId", (long)diamond_id);
      str(b, "diamondTitle", diamond_title);
   }
   if (simu_rec_on())
      num(b, "rec", simu_rec_session());
   if (rec_fails)
      num(b, "recFails", rec_fails);
   if (select_held)
      num(b, "held", 1);
   if (win_count)
   {
      int i;
      lit(b, "\"won\":[");
      for (i = 0; i < win_count; i++)
      {
         lit(b, "{");
         num(b, "id", (long)wins[i].id);
         str(b, "title", wins[i].title);
         str(b, "game", wins[i].game);
         str(b, "file", wins[i].file);
         close_with(b, '}');
         lit(b, ",");
      }
      close_with(b, ']');
      lit(b, ",");
   }
   {
      int n;
      char file[PATH_MAX_LENGTH];
      pthread_mutex_lock(&lock);
      n = shots;
      strlcpy(file, shot_file, sizeof(file));
      pthread_mutex_unlock(&lock);
      if (n)
      {
         num(b, "shots", n);
         str(b, "shot", file);
      }
   }
   close_with(b, '}');
}

static void publish(void)
{
   retro_time_t now = cpu_features_get_time_usec();
   buf_t b          = { NULL, 0, 0 };
   if (alive() != was_alive)
   {
      was_alive = alive();
      dirty     = true;
   }
   /* Values also change by themselves, for example during a download. */
   if (!dirty && now < next_look)
      return;
   dirty     = false;
   next_look = now + 200000;
   build(&b, now);
   if (!b.s)
      return;
   pthread_mutex_lock(&lock);
   if (page && page_len == b.n && !memcmp(page, b.s, b.n))
      free(b.s);
   else
   {
      free(page);
      page     = b.s;
      page_len = b.n;
      page_no++;
   }
   pthread_mutex_unlock(&lock);
}

/* ---- Called from RetroArch ---- */

/* A message or the progress of a task. */
void simu_note(const char *text)
{
   if (string_is_empty(text))
      return;
   strlcpy(note, text, sizeof(note));
   note_until = cpu_features_get_time_usec() + 3000000;
   dirty      = true;
}

bool simu_holds(void)
{
   bool h;
   pthread_mutex_lock(&lock);
   h = holding != 0;
   pthread_mutex_unlock(&lock);
   return h;
}

/* Every achievement of a game is earned: the app celebrates it, where RetroArch would show a banner. */
void simu_complete(unsigned id, const char *title)
{
   if (!config_get_ptr()->bools.cheevos_visibility_mastery)
      return;
   diamonds++;
   diamond_id = id;
   strlcpy(diamond_title, title ? title : "", sizeof(diamond_title));
   dirty = true;
}

/* A screenshot was written, or couldn't be: then file is empty. On the thread that writes it. */
void simu_shot(const char *file)
{
   if (!config_get_ptr()->bools.notification_show_screenshot || (*won_dir && !strncmp(file, won_dir, strlen(won_dir))))
      return;
   pthread_mutex_lock(&lock);
   shots++;
   strlcpy(shot_file, file, sizeof(shot_file));
   pthread_mutex_unlock(&lock);
}

/* An achievement was just earned: before anything about it is on the screen, the picture of that moment is taken. */
void simu_won(unsigned id, const char *title, const char *game)
{
   static char last[512];
   static retro_time_t last_at;
   won_t *more;
   retro_time_t now = cpu_features_get_time_usec();
   if (id > NOT_OF_A_GAME || !(more = (won_t*)realloc(wins, (win_count + 1) * sizeof(*wins))))
      return;
   wins = more;
   more = &wins[win_count++];
   memset(more, 0, sizeof(*more));
   more->id = id;
   strlcpy(more->title, title ? title : "", sizeof(more->title));
   strlcpy(more->game, game ? game : "", sizeof(more->game));
   if (*won_dir && win_count <= WON_PICTURES)
   {
      const void *frame = video_state_get_ptr()->frame_cache_data;
      snprintf(more->file, sizeof(more->file), "%s/%u-%ld.png", won_dir, id, (long)time(NULL));
      if (take_screenshot(NULL, more->file, false, frame && frame == RETRO_HW_FRAME_BUFFER_VALID, true, true))
      {
         strlcpy(last, more->file, sizeof(last));
         last_at = now;
      }
      /* Only one is written at a time. Two at the same moment show the same. */
      else
         strlcpy(more->file, now - last_at < 2000000 ? last : "", sizeof(more->file));
   }
   dirty = true;
}

/* The person's buttons for a screenshot, held together. */
static bool pressed(uint32_t mask, bool *done, const input_bits_t *held)
{
   unsigned i;
   if (!mask)
      return false;
   for (i = 0; i <= RETRO_DEVICE_ID_JOYPAD_R3; i++)
      if ((mask >> i & 1) && !BIT256_GET_PTR(held, i))
      {
         *done = false;
         return false;
      }
   if (*done)
      return false;
   *done = true;
   return true;
}
static void look_for_shot(const input_bits_t *held)
{
   if (pressed(rec_mask, &rec_done, held) && !alive() && playing())
   {
      if (!simu_rec_toggle())
         rec_fails++;
      dirty = true;
   }
   if (!pressed(shot_mask, &shot_done, held))
      return;
   if (!alive() && playing() && !command_event(CMD_EVENT_TAKE_SCREENSHOT, NULL))
      simu_shot("");
}

static void open_states(void)
{
   command_event(CMD_EVENT_MENU_TOGGLE, NULL);
   if (alive())
   {
      strlcpy(way, msg_hash_to_str(MENU_ENUM_LABEL_SAVESTATE_LIST), sizeof(way));
      patience = 0;
   }
}

/* All buttons, as RetroArch has just read them; the game gets them all the same. True: the menu is to open or close, which RetroArch does the way it does for its own buttons. */
bool simu_buttons(const input_bits_t *held)
{
   retro_time_t now = cpu_features_get_time_usec();
   bool shown       = false;
   bool menu        = pressed(menu_mask, &menu_done, held) && playing();
   look_for_shot(held);
   if (pressed(states_mask, &states_done, held) && !alive() && playing())
      open_states();
   if (!BIT256_GET_PTR(held, RETRO_DEVICE_ID_JOYPAD_SELECT) || alive() || !playing())
      select_since = 0;
   else
   {
      if (!select_since)
         select_since = now;
      shown = now - select_since > HOLD_US;
   }
   if (shown != select_held)
   {
      select_held = shown;
      dirty       = true;
   }
   return menu;
}

/* Android's own Back. It comes while the buttons are being read, so it waits for the next frame. */
void simu_back(void) { back = true; }

/* What it calls itself at RetroAchievements: it is a changed RetroArch, so it mustn't go by that name. */
static char agent[64] = "Simu/0";
const char *simu_agent(void) { return agent; }

static void typed(const char *text, bool cancel)
{
   input_driver_state_t *in = input_state_get_ptr();
   if (!menu_input_dialog_get_display_kb() || !in->keyboard_line.enabled)
      return;
   input_keyboard_line_clear(in);
   if (!cancel && *text)
      input_keyboard_line_append(&in->keyboard_line, text, strlen(text));
   /* Its own path for Return: takes the text, closes the line and lets the buttons work again. */
   if (cancel)
   {
      if (in->keyboard_line.cb)
         in->keyboard_line.cb(in->keyboard_line.userdata, NULL);
      input_keyboard_line_free(in);
      in->flags &= ~INP_FLAG_KB_MAPPING_BLOCKED;
   }
   else
      input_keyboard_event(true, RETROK_RETURN, '\n', 0, RETRO_DEVICE_KEYBOARD);
}

/* The app's button setups: for this game, and for all games of its console. RetroArch saves what is changed in its menu to the one in use. */
static char remaps[2][PATH_MAX_LENGTH];
bool simu_remap(int which)
{
   bool ok;
   config_file_t *c = *remaps[which] ? config_file_new_from_path_to_string(remaps[which]) : NULL;
   if (!c)
      return false;
   ok = input_remapping_load_file(c, remaps[which]);
   config_file_free(c);
   return ok;
}

/* Once per frame, before anything else. */
void simu_pump(void)
{
   simu_rec_look();
   if (!alive())
      pending = MENU_ACTION_NOOP;          /* it came too late */
   if (back && !*way)
   {
      if (alive()) pending = MENU_ACTION_CANCEL;
      else         command_event(CMD_EVENT_MENU_TOGGLE, NULL);
   }
   back = false;
   for (;;)
   {
      job_t j;
      pthread_mutex_lock(&lock);
      if (!job_count || pending != MENU_ACTION_NOOP)
      {
         pthread_mutex_unlock(&lock);
         break;
      }
      j         = jobs[job_first];
      job_first = (job_first + 1) % (int)ARRAY_SIZE(jobs);
      job_count--;
      pthread_mutex_unlock(&lock);
      switch (j.what)
      {
         case DO_ACTION:
            if (alive())
               pending = (enum menu_action)j.arg;
            break;
         case DO_SELECT:
         {
            file_list_t *l = rows();
            if (alive() && l && j.arg >= 0 && (size_t)j.arg < l->size)
               menu_state_get_ptr()->selection_ptr = (size_t)j.arg;
            break;
         }
         case DO_TEXT:        typed(j.text ? j.text : "", false); break;
         case DO_CANCEL_TEXT: typed("", true); break;
         case DO_TOGGLE:      command_event(CMD_EVENT_MENU_TOGGLE, NULL); break;
         case DO_OPEN:
            strlcpy(way, j.text ? j.text : "", sizeof(way));
            patience = 0;
            bottom   = 1;
            break;
         case DO_QUIT:        command_event(CMD_EVENT_QUIT, NULL); break;
      }
      free(j.text);
      dirty = true;
   }
   publish();
}

/* Follows the way that DO_OPEN gave, one page per call. */
static enum menu_action walk(void)
{
   char want[128];
   size_t i;
   char *slash    = strchr(way, '/');
   size_t n       = slash ? (size_t)(slash - way) : strlen(way);
   file_list_t *l = rows();
   strlcpy(want, way, n + 1 < sizeof(want) ? n + 1 : sizeof(want));
   for (i = 0; l && i < l->size; i++)
      if (string_is_equal(l->list[i].label, want))
      {
         menu_state_get_ptr()->selection_ptr = i;
         if (slash) memmove(way, slash + 1, strlen(slash + 1) + 1);
         else       way[0] = '\0';
         patience = 0;
         if (!playing())
            bottom++;
         return MENU_ACTION_OK;
      }
   /* The page may still be loading. When it never comes, stay where it got to. */
   if (++patience > (playing() ? 30 : 120))
      way[0] = '\0';
   return MENU_ACTION_NOOP;
}

/* The menu is about to take one step with what the buttons said. */
enum menu_action simu_action(enum menu_action action)
{
   if (*way)
      action = walk();
   else if (pending != MENU_ACTION_NOOP)
      action = pending;
   pending = MENU_ACTION_NOOP;
   if (action != MENU_ACTION_NOOP)
      dirty = true;
   if (menu_input_dialog_get_display_kb())
      return action;
   if (quick())
   {
      /* Back closes the menu here; the page above it, RetroArch's main menu, is on the button that searches elsewhere. */
      if (action == MENU_ACTION_CANCEL) { command_event(CMD_EVENT_MENU_TOGGLE, NULL); return MENU_ACTION_NOOP; }
      if (action == MENU_ACTION_SEARCH) return MENU_ACTION_CANCEL;
   }
   else if (action == MENU_ACTION_CANCEL && depth() <= bottom)
   {
      /* Back from where the app came in. */
      command_event(playing() ? CMD_EVENT_MENU_TOGGLE : CMD_EVENT_QUIT, NULL);
      return MENU_ACTION_NOOP;
   }
   return action;
}

/* ---- The menu driver ---- */

static void *simu_init(void **userdata, bool threaded)
{
   menu_handle_t *menu = (menu_handle_t*)calloc(1, sizeof(*menu));
   *userdata           = calloc(1, 1);     /* nothing to keep, but RetroArch frees it */
   dirty               = true;
   return menu;
}
static void simu_message(void *data, const char *msg)
{
   if (strcmp(message, msg ? msg : ""))
      dirty = true;
   strlcpy(message, msg ? msg : "", sizeof(message));
}
static void simu_render(void *data, unsigned w, unsigned h, bool idle)
{
   menu_handle_t *menu = menu_state_get_ptr()->driver_data;
   /* A message box is sent again with every step while it is open. */
   if (*message && menu && string_is_empty(menu->menu_state_msg))
      simu_message(NULL, "");
}
static void simu_populate(void *data, const char *path, const char *label, unsigned k) { dirty = true; }
static void simu_toggle(void *data, bool on)
{
   dirty = true;
   /* Always from the top: not where the menu was left the last time. */
   if (on && playing())
   {
      bottom = 1;
      way[0] = '\0';
      menu_driver_ctl(RARCH_MENU_CTL_SET_PENDING_QUICK_MENU, NULL);
   }
}
static void simu_clear(void *data, bool pending_push) { dirty = true; }

menu_ctx_driver_t menu_ctx_simu = {
   .render_messagebox = simu_message,
   .render            = simu_render,
   .init              = simu_init,
   .populate_entries  = simu_populate,
   .toggle            = simu_toggle,
   .navigation_clear  = simu_clear,
   .navigation_set    = simu_clear,
   .ident             = "simu",
   .entry_action      = generic_menu_entry_action,
};

/* ---- Called from the app, on any thread ---- */

/* The newest page when it isn't the one with this number, otherwise null. The number comes first, then a line break. */
JNIEXPORT jbyteArray JNICALL Java_com_simu_app_Retro_page(JNIEnv *env, jobject self, jint seen)
{
   jbyteArray out = NULL;
   pthread_mutex_lock(&lock);
   if (page && page_no != seen)
   {
      char head[16];
      int n = snprintf(head, sizeof(head), "%d\n", page_no);
      if ((out = (*env)->NewByteArray(env, (jsize)(n + page_len))))
      {
         (*env)->SetByteArrayRegion(env, out, 0, n, (const jbyte*)head);
         (*env)->SetByteArrayRegion(env, out, n, (jsize)page_len, (const jbyte*)page);
      }
   }
   pthread_mutex_unlock(&lock);
   return out;
}

JNIEXPORT void JNICALL Java_com_simu_app_Retro_send(JNIEnv *env, jobject self, jint what, jint arg, jbyteArray text)
{
   char *s = NULL;
   if (text)
   {
      jsize n = (*env)->GetArrayLength(env, text);
      if ((s = (char*)calloc(1, (size_t)n + 1)))
         (*env)->GetByteArrayRegion(env, text, 0, n, (jbyte*)s);
   }
   pthread_mutex_lock(&lock);
   if (job_count < (int)ARRAY_SIZE(jobs))
   {
      job_t *j = &jobs[(job_first + job_count++) % (int)ARRAY_SIZE(jobs)];
      j->what  = what;
      j->arg   = arg;
      j->text  = s;
      s        = NULL;
   }
   pthread_mutex_unlock(&lock);
   free(s);
}

/* Before RetroArch starts. */
JNIEXPORT void JNICALL Java_com_simu_app_Retro_agent(JNIEnv *env, jobject self, jbyteArray text)
{
   jsize n = (*env)->GetArrayLength(env, text);
   if (n >= (jsize)sizeof(agent))
      n = sizeof(agent) - 1;
   (*env)->GetByteArrayRegion(env, text, 0, n, (jbyte*)agent);
   agent[n] = '\0';
}

/* Before RetroArch starts: where the setup for the game (0) or the console (1) is, whether there is one or not. */
JNIEXPORT void JNICALL Java_com_simu_app_Retro_remap(JNIEnv *env, jobject self, jint which, jbyteArray path)
{
   jsize n = (*env)->GetArrayLength(env, path);
   if (which < 0 || which > 1 || n >= PATH_MAX_LENGTH)
      return;
   (*env)->GetByteArrayRegion(env, path, 0, n, (jbyte*)remaps[which]);
   remaps[which][n] = '\0';
}

/* Before RetroArch starts: the buttons that take a screenshot, and where pictures of achievements go. */
JNIEXPORT void JNICALL Java_com_simu_app_Retro_shot(JNIEnv *env, jobject self, jint mask) { shot_mask = (uint32_t)mask; }
JNIEXPORT void JNICALL Java_com_simu_app_Retro_rec(JNIEnv *env, jobject self, jint mask) { rec_mask = (uint32_t)mask; }
JNIEXPORT void JNICALL Java_com_simu_app_Retro_keys(JNIEnv *env, jobject self, jint menu, jint states) { menu_mask = (uint32_t)menu; states_mask = (uint32_t)states; }
JNIEXPORT void JNICALL Java_com_simu_app_Retro_won(JNIEnv *env, jobject self, jbyteArray path)
{
   jsize n = (*env)->GetArrayLength(env, path);
   if (n > 400)
      return;
   (*env)->GetByteArrayRegion(env, path, 0, n, (jbyte*)won_dir);
   won_dir[n] = '\0';
}

/* Memory cards, set before RetroArch starts. All blank for most games. */
static char card_save[PATH_MAX_LENGTH], card_dir[PATH_MAX_LENGTH], card_key[128], card_value[64];
static void take(JNIEnv *env, jbyteArray from, char *to, size_t size)
{
   jsize n = (*env)->GetArrayLength(env, from);
   if ((size_t)n >= size)
      n = 0;
   (*env)->GetByteArrayRegion(env, from, 0, n, (jbyte*)to);
   to[n] = '\0';
}
JNIEXPORT void JNICALL Java_com_simu_app_Retro_cards(JNIEnv *env, jobject self, jbyteArray save, jbyteArray dir, jbyteArray key, jbyteArray value)
{
   take(env, save,  card_save,  sizeof(card_save));
   take(env, dir,   card_dir,   sizeof(card_dir));
   take(env, key,   card_key,   sizeof(card_key));
   take(env, value, card_value, sizeof(card_value));
}
/* RetroArch keeps the save of the game in this file. */
void simu_savefile(char *path, size_t size) { if (*card_save) strlcpy(path, card_save, size); }
/* The core looks for its other cards in this folder. */
const char *simu_save_dir(const char *dir) { return *card_dir ? card_dir : dir; }
/* One setting of the core, for this game only: it isn't written down. */
const char *simu_option(const char *key, const char *value) { return *card_key && key && !strcmp(key, card_key) ? card_value : value; }

JNIEXPORT void JNICALL Java_com_simu_app_Retro_hold(JNIEnv *env, jobject self, jboolean on)
{
   pthread_mutex_lock(&lock);
   holding = on;
   pthread_mutex_unlock(&lock);
}

/* The checksum RetroAchievements knows a game by, exactly as RetroArch finds it when the game starts. null: this file has none.
 * In a process of its own, where no game runs. */
void simu_hash_hooks(void);
JNIEXPORT jstring JNICALL Java_com_simu_app_Checksums_of(JNIEnv *env, jobject self, jbyteArray path, jint console)
{
   char file[PATH_MAX_LENGTH], hash[33];
   rc_hash_iterator_t it;
   int ok;
   jsize n = (*env)->GetArrayLength(env, path);
   if (n >= (jsize)sizeof(file))
      return NULL;
   (*env)->GetByteArrayRegion(env, path, 0, n, (jbyte*)file);
   file[n] = '\0';
   hash[0] = '\0';
   simu_hash_hooks();
   rc_hash_initialize_iterator(&it, file, NULL, 0);
   if (string_is_equal_noncase(path_get_extension(file), "rvz"))
   {
      it.callbacks.filereader.open  = rcheevos_rvz_open;
      it.callbacks.filereader.seek  = rcheevos_rvz_seek;
      it.callbacks.filereader.tell  = rcheevos_rvz_tell;
      it.callbacks.filereader.read  = rcheevos_rvz_read;
      it.callbacks.filereader.close = rcheevos_rvz_close;
   }
   ok = rc_hash_generate(hash, (uint32_t)console, &it);
   rc_hash_destroy_iterator(&it);
   return ok ? (*env)->NewStringUTF(env, hash) : NULL;
}
