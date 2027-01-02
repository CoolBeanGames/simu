/* Recording a game for Simu: a recording driver of RetroArch that only hands over. RetroArch gives it the pictures and the sound of the game,
 * without the menu, messages or anything else of the phone. The app takes them on a thread of its own, lets Android encode them and writes the file (Recorder.kt).
 * When the app is too slow, pictures are left out; the game never waits.
 *
 * This file is part of Simu. It is free software under the GNU General Public License, version 3 or later, like RetroArch. */

#include <jni.h>
#include <pthread.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

#include "configuration.h"
#include "command.h"
#include "retroarch.h"
#include "runloop.h"
#include "gfx/video_driver.h"
#include "record/record_driver.h"

#define FRAMES 3                /* pictures that may wait */
#define RATE   48000            /* what every encoder takes */
#define SOUND  (RATE * 2)       /* two seconds of it, in samples of both sides */

typedef struct { uint8_t *data; size_t room; unsigned w, h; size_t pitch; int64_t at; } frame_t;

static pthread_mutex_t rec_lock = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t rec_news  = PTHREAD_COND_INITIALIZER;
/* Under the lock. */
static frame_t frames[FRAMES];
static int frame_first, frame_count, frame_busy;   /* busy: the app is reading the first one */
static int16_t *sound;                             /* both sides, one after the other, in a ring */
static size_t sound_first, sound_count;            /* in pairs */
static bool running;
static int session;                                /* goes up with every recording */
static unsigned out_w, out_h, out_fps;
static enum ffemu_pix_format pix;
/* Only on RetroArch's thread. */
static double rate, step_at;
static int16_t last_l, last_r;
static int64_t heard, last_at, pace, silent;
static double fps;
static int skip;                                   /* the first pictures of the graphics chip may be older than the recording */

static unsigned even16(double v) { unsigned n = (unsigned)(v / 16.0 + 0.5) * 16; return n < 128 ? 128 : n; }

static void *rec_init(const struct record_params *p)
{
   static int token;
   double h = p->out_height, aspect = p->aspect_ratio > 0.1f ? p->aspect_ratio : 4.0 / 3.0;
   if (!p->out_width || !p->out_height)
      return NULL;
   if (p->video_gpu_record)
      while (h > 1100) h /= 2;
   else                          /* big enough that the pixels of old games stay sharp */
   {
      unsigned times = (unsigned)(720 / h);
      if (times > 1) h *= times;
      while (h > 1100) h /= 2;
   }
   pthread_mutex_lock(&rec_lock);
   if (!sound && !(sound = (int16_t*)malloc(SOUND * 2 * sizeof(int16_t))))
   {
      pthread_mutex_unlock(&rec_lock);
      return NULL;
   }
   fps       = p->fps > 10 && p->fps < 241 ? p->fps : 60;
   /* Reading the picture back from the graphics chip costs the most: every second one is enough. */
   out_fps   = p->video_gpu_record || fps < 45 ? 30 : 60;
   out_h     = even16(h);
   out_w     = even16(h * aspect);
   if (out_w > 1920) out_w = 1920;
   pix       = p->pix_fmt;
   rate      = p->samplerate > 1000 ? p->samplerate : RATE;
   step_at   = 0; last_l = last_r = 0; heard = 0; silent = 0; last_at = -1000000;
   skip      = p->video_gpu_record ? 4 : 0;
   pace      = (int64_t)(1000000.0 / out_fps * 0.75);
   /* A picture the app is still reading stays where it is. */
   frame_count = frame_busy; sound_first = sound_count = 0;
   running   = true;
   session++;
   pthread_cond_broadcast(&rec_news);
   pthread_mutex_unlock(&rec_lock);
   return &token;
}

static bool rec_end(void *data)
{
   pthread_mutex_lock(&rec_lock);
   running = false;
   pthread_cond_broadcast(&rec_news);
   pthread_mutex_unlock(&rec_lock);
   return true;
}
static void rec_free(void *data) { rec_end(data); }

/* The time of the game: what was heard so far. So a pause isn't in the video. Without sound the pictures are counted. */
static int64_t game_time(void) { return heard ? heard * 1000000 / RATE : (int64_t)(silent * 1000000.0 / fps); }

/* Whether the next picture is needed at all. Asked before it is read back from the graphics chip. */
bool simu_rec_wants(void) { bool yes = game_time() - last_at >= pace; if (!yes) silent++; return yes; }

static bool rec_video(void *data, const struct record_video_data *v)
{
   int64_t at = game_time();
   size_t line, size;
   frame_t *f;
   unsigned y;
   silent++;
   if (v->is_dupe || !v->data || at - last_at < pace)
      return true;
   if (skip)
   {
      skip--;
      return true;
   }
   line = v->width * (pix == FFEMU_PIX_ARGB8888 ? 4 : pix == FFEMU_PIX_BGR24 ? 3 : 2);
   size = line * v->height;
   pthread_mutex_lock(&rec_lock);
   if (!running || frame_count == FRAMES)
   {
      pthread_mutex_unlock(&rec_lock);
      return true;
   }
   f = &frames[(frame_first + frame_count) % FRAMES];
   pthread_mutex_unlock(&rec_lock);
   /* Only this thread fills free ones. */
   if (f->room < size)
   {
      uint8_t *more = (uint8_t*)realloc(f->data, size);
      if (!more)
         return true;
      f->data = more;
      f->room = size;
   }
   for (y = 0; y < v->height; y++)
      memcpy(f->data + y * line, (const uint8_t*)v->data + (ptrdiff_t)y * v->pitch, line);
   f->w = v->width; f->h = v->height; f->pitch = line; f->at = at;
   last_at = at;
   pthread_mutex_lock(&rec_lock);
   frame_count++;
   pthread_cond_signal(&rec_news);
   pthread_mutex_unlock(&rec_lock);
   return true;
}

static bool rec_audio(void *data, const struct record_audio_data *a)
{
   const int16_t *s = (const int16_t*)a->data;
   size_t i;
   double step = rate / RATE;
   pthread_mutex_lock(&rec_lock);
   for (i = 0; i < a->frames; i++)
   {
      /* Between the last sample (0) and this one (1). */
      for (; step_at < 1; step_at += step)
      {
         size_t to = (sound_first + sound_count) % SOUND;
         heard++;
         if (sound_count == SOUND)
         {
            sound_first = (sound_first + 1) % SOUND;     /* the app hangs: the oldest goes */
            sound_count--;
         }
         sound[to * 2]     = (int16_t)(last_l + (s[i * 2]     - last_l) * step_at);
         sound[to * 2 + 1] = (int16_t)(last_r + (s[i * 2 + 1] - last_r) * step_at);
         sound_count++;
      }
      step_at -= 1;
      last_l   = s[i * 2];
      last_r   = s[i * 2 + 1];
   }
   pthread_cond_signal(&rec_news);
   pthread_mutex_unlock(&rec_lock);
   return true;
}

const record_driver_t record_simu = { rec_init, rec_free, rec_video, rec_audio, rec_end, "simu" };

/* ---- On RetroArch's thread ---- */

bool simu_rec_on(void) { return recording_state_get_ptr()->data != NULL; }
int simu_rec_session(void) { return simu_rec_on() ? session : 0; }
/* For the video drivers: whether pictures are read back from the graphics chip now, without waiting for it. They prepare that only when they start,
 * and a recording starts in the middle of a game; so they ask here whether a new one began. */
bool simu_rec_chip(void) { return simu_rec_on() && video_state_get_ptr()->record_gpu_buffer; }
bool simu_rec_fresh(void)
{
   static int had;
   if (!simu_rec_chip() || had == session)
      return false;
   had = session;
   return true;
}

bool simu_rec_toggle(void)
{
   settings_t *set = config_get_ptr();
   bool was = set->bools.video_gpu_record, ok;
   if (simu_rec_on())
      return command_event(CMD_EVENT_RECORD_DEINIT, NULL);
   /* The pictures of the core itself are far cheaper, but they lie on their side in games for a turned screen. */
   set->bools.video_gpu_record = retroarch_get_rotation() != 0;
   ok = command_event(CMD_EVENT_RECORD_INIT, NULL);
   set->bools.video_gpu_record = was;
   return ok && simu_rec_on();
}

/* ---- On the app's thread ---- */

/* Waits a little for recording number of. 1: a picture, 2: sound, 3: both, 0: nothing yet, -1: it is over and everything was taken. */
JNIEXPORT jint JNICALL Java_com_simu_app_Retro_recWait(JNIEnv *env, jobject self, jint of, jint ms)
{
   int what;
   struct timespec t;
   clock_gettime(CLOCK_REALTIME, &t);
   t.tv_nsec += (long)(ms % 1000) * 1000000;
   t.tv_sec  += ms / 1000 + t.tv_nsec / 1000000000;
   t.tv_nsec %= 1000000000;
   pthread_mutex_lock(&rec_lock);
   if (of == session && running && !frame_count && sound_count < 1024)
      pthread_cond_timedwait(&rec_news, &rec_lock, &t);
   what = (frame_count ? 1 : 0) | (sound_count >= 1024 || (!running && sound_count) ? 2 : 0);
   if (of != session || (!what && !running))
      what = -1;
   pthread_mutex_unlock(&rec_lock);
   return what;
}

/* Width, height and pictures in a second. */
JNIEXPORT jintArray JNICALL Java_com_simu_app_Retro_recSize(JNIEnv *env, jobject self)
{
   jint v[3];
   jintArray a = (*env)->NewIntArray(env, 3);
   pthread_mutex_lock(&rec_lock);
   v[0] = (jint)out_w; v[1] = (jint)out_h; v[2] = (jint)out_fps;
   pthread_mutex_unlock(&rec_lock);
   if (a)
      (*env)->SetIntArrayRegion(env, a, 0, 3, v);
   return a;
}

/* Sound into a direct buffer; how many bytes. */
JNIEXPORT jint JNICALL Java_com_simu_app_Retro_recSound(JNIEnv *env, jobject self, jobject to, jint room)
{
   int16_t *d = (int16_t*)(*env)->GetDirectBufferAddress(env, to);
   size_t n = (size_t)room / 4, i;
   if (!d || room < 4)
      return 0;
   pthread_mutex_lock(&rec_lock);
   if (n > sound_count)
      n = sound_count;
   for (i = 0; i < n; i++)
      memcpy(d + i * 2, sound + ((sound_first + i) % SOUND) * 2, 4);
   sound_first  = (sound_first + n) % SOUND;
   sound_count -= n;
   pthread_mutex_unlock(&rec_lock);
   return (jint)(n * 4);
}

static void rgb_of(const frame_t *f, enum ffemu_pix_format pf, unsigned x, const uint8_t *row, int *r, int *g, int *b)
{
   if (pf == FFEMU_PIX_ARGB8888)
   {
      uint32_t c = ((const uint32_t*)row)[x];
      *r = c >> 16 & 255; *g = c >> 8 & 255; *b = c & 255;
   }
   else if (pf == FFEMU_PIX_BGR24)
   {
      *b = row[x * 3]; *g = row[x * 3 + 1]; *r = row[x * 3 + 2];
   }
   else
   {
      uint16_t c = ((const uint16_t*)row)[x];
      *r = (c >> 11) * 255 / 31; *g = (c >> 5 & 63) * 255 / 63; *b = (c & 31) * 255 / 31;
   }
}

/* The next picture, in its final size, into the encoder's own memory (BT.601, limited range). Returns its time in microseconds, or -1. */
JNIEXPORT jlong JNICALL Java_com_simu_app_Retro_recPicture(JNIEnv *env, jobject self, jobject yb, jobject ub, jobject vb, jint w, jint h, jint ys, jint uvs, jint uvp)
{
   uint8_t *yp = (uint8_t*)(*env)->GetDirectBufferAddress(env, yb), *up = (uint8_t*)(*env)->GetDirectBufferAddress(env, ub), *vp = (uint8_t*)(*env)->GetDirectBufferAddress(env, vb);
   jlong yn = (*env)->GetDirectBufferCapacity(env, yb), un = (*env)->GetDirectBufferCapacity(env, ub), vn = (*env)->GetDirectBufferCapacity(env, vb);
   frame_t *f;
   enum ffemu_pix_format pf;
   uint16_t *map;
   int64_t at = -1;
   int x, y, from_before = -1;
   if (!yp || !up || !vp || w < 2 || h < 2 || ys < w
         || (jlong)(h - 1) * ys + w > yn || (jlong)(h / 2 - 1) * uvs + (w / 2 - 1) * uvp + 1 > un || (jlong)(h / 2 - 1) * uvs + (w / 2 - 1) * uvp + 1 > vn)
      return -1;
   pthread_mutex_lock(&rec_lock);
   if (!frame_count)
   {
      pthread_mutex_unlock(&rec_lock);
      return -1;
   }
   f          = &frames[frame_first];
   pf         = pix;
   frame_busy = 1;
   pthread_mutex_unlock(&rec_lock);
   if ((map = (uint16_t*)malloc(w * sizeof(*map))) && f->w && f->h)
   {
      at = f->at;
      for (x = 0; x < w; x++)
         map[x] = (uint16_t)((uint64_t)x * f->w / w);
      for (y = 0; y < h; y++)
      {
         int from           = (int)((uint64_t)y * f->h / h);
         const uint8_t *row = f->data + from * f->pitch;
         uint8_t *to        = yp + (size_t)y * ys;
         int r, g, b;
         if (from == from_before)
            memcpy(to, to - ys, w);                      /* the same line again */
         else
         {
            int had = -1;
            uint8_t v = 0;
            for (x = 0; x < w; x++)
            {
               if (map[x] != had)
               {
                  had = map[x];
                  rgb_of(f, pf, had, row, &r, &g, &b);
                  v = (uint8_t)(((66 * r + 129 * g + 25 * b + 128) >> 8) + 16);
               }
               to[x] = v;
            }
         }
         from_before = from;
         if (!(y & 1))
            for (x = 0; x < w / 2; x++)
            {
               size_t o = (size_t)(y / 2) * uvs + (size_t)x * uvp;
               rgb_of(f, pf, map[x * 2], row, &r, &g, &b);
               up[o] = (uint8_t)(((-38 * r - 74 * g + 112 * b + 128) >> 8) + 128);
               vp[o] = (uint8_t)(((112 * r - 94 * g - 18 * b + 128) >> 8) + 128);
            }
      }
   }
   free(map);
   pthread_mutex_lock(&rec_lock);
   frame_busy  = 0;
   frame_first = (frame_first + 1) % FRAMES;
   frame_count--;
   pthread_mutex_unlock(&rec_lock);
   return (jlong)at;
}

/* The app can't go on (no space, no encoder): RetroArch stops it at the next frame. */
static volatile int give_up;
JNIEXPORT void JNICALL Java_com_simu_app_Retro_recStop(JNIEnv *env, jobject self, jint of) { give_up = of; }
void simu_rec_look(void)
{
   int of = give_up;
   if (!of)
      return;
   give_up = 0;
   if (simu_rec_on() && of == session)
      command_event(CMD_EVENT_RECORD_DEINIT, NULL);
}
