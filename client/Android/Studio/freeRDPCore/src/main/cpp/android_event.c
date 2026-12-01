/**
 * FreeRDP: A Remote Desktop Protocol Implementation
 * Android Event System
 *
 * Copyright 2010-2012 Marc-Andre Moreau <marcandre.moreau@gmail.com>
 * Copyright 2013 Thincast Technologies GmbH, Author: Martin Fleisz
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 */

#include <freerdp/config.h>

#include <winpr/crt.h>
#include <winpr/interlocked.h>

#include <freerdp/freerdp.h>
#include <freerdp/client.h>
#include <freerdp/input.h>
#include <freerdp/log.h>

#define TAG CLIENT_TAG("android")

#include "android_freerdp.h"
#include "android_cliprdr.h"

/* Network-thread-only RDPEI dispatch. Never use FreeRDP's mouse fallback. */
static BOOL android_touch_channel_ready(androidContext* afc)
{
    RdpeiClientContext* touch = afc->common.rdpei;
    return touch && touch->IsReady && touch->IsReady(touch);
}

void android_touch_cancel_all(freerdp* inst)
{
    androidContext* afc = (androidContext*)inst->context;
    RdpeiClientContext* touch = afc->common.rdpei;
    if (touch && !android_touch_channel_ready(afc))
        return; /* suspended: retain contact records for cancellation on resume */
    for (INT32 id = 0; id < 32; id++)
    {
        if (afc->ahTouchActive[id] && touch && touch->TouchCancel)
        {
            INT32 contactId = 0;
            const UINT rc = touch->TouchCancel(touch, id, afc->ahTouchX[id],
                                              afc->ahTouchY[id], &contactId);
            if (rc != CHANNEL_RC_OK)
                WLog_WARN(TAG, "Direct Touch cancellation failed: %u", rc);
        }
        afc->ahTouchActive[id] = FALSE;
    }
}

void android_touch_refresh(freerdp* inst)
{
    androidContext* afc = (androidContext*)inst->context;
    const BOOL ready = android_touch_channel_ready(afc);
    if (!ready && InterlockedCompareExchange(&afc->ahTouchReady, 0, 0))
        InterlockedIncrement(&afc->ahTouchGeneration);
    if (ready && !InterlockedCompareExchange(&afc->ahTouchReady, 0, 0))
        android_touch_cancel_all(inst); /* clear pre-suspension contacts before accepting input */
    InterlockedExchange(&afc->ahTouchReady, ready ? 1 : 0);
}

static void android_process_touch(freerdp* inst, const ANDROID_EVENT_TOUCH* event)
{
    androidContext* afc = (androidContext*)inst->context;
    if (event->generation != InterlockedCompareExchange(&afc->ahTouchGeneration, 0, 0))
        return;
    if (event->action == 4)
    {
        android_touch_cancel_all(inst);
        return;
    }
    const INT32 id = event->id;
    if (id < 0 || id >= 32 || !android_touch_channel_ready(afc))
        return;
    RdpeiClientContext* touch = afc->common.rdpei;
    const UINT32 width = freerdp_settings_get_uint32(inst->context->settings, FreeRDP_DesktopWidth);
    const UINT32 height = freerdp_settings_get_uint32(inst->context->settings, FreeRDP_DesktopHeight);
    if (!width || !height) return;
    const INT32 x = (INT32)MIN((UINT32)event->x, width - 1);
    const INT32 y = (INT32)MIN((UINT32)event->y, height - 1);
    INT32 contactId = -1;
    UINT rc = CHANNEL_RC_OK;
    if (event->action == 0)
    {
        if (afc->ahTouchActive[id])
        {
            rc = touch->TouchCancel(touch, id, afc->ahTouchX[id], afc->ahTouchY[id], &contactId);
            afc->ahTouchActive[id] = FALSE;
            if (rc != CHANNEL_RC_OK)
                return;
        }
        rc = touch->TouchBegin(touch, id, x, y, &contactId);
        if (rc == CHANNEL_RC_OK && contactId < 0) rc = ERROR_NOT_READY;
        afc->ahTouchActive[id] = (rc == CHANNEL_RC_OK);
    }
    else if (afc->ahTouchActive[id])
    {
        if (event->action == 1)
            rc = touch->TouchUpdate(touch, id, x, y, &contactId);
        else if (event->action == 2)
            rc = touch->TouchEnd(touch, id, x, y, &contactId);
        else
            rc = touch->TouchCancel(touch, id, x, y, &contactId);
        if (event->action != 1)
            afc->ahTouchActive[id] = FALSE;
    }
    afc->ahTouchX[id] = x;
    afc->ahTouchY[id] = y;
    if (rc != CHANNEL_RC_OK)
    {
        WLog_WARN(TAG, "Direct Touch event failed: %u", rc);
        android_touch_cancel_all(inst);
        InterlockedIncrement(&afc->ahTouchGeneration);
        InterlockedExchange(&afc->ahTouchReady, 0);
    }
}

/* Merges a pure move into a pure move still waiting at the tail of the queue */
WINPR_ATTR_NODISCARD
static BOOL android_coalesce_cursor_move(ANDROID_EVENT_QUEUE* queue, const ANDROID_EVENT* event)
{
	WINPR_ASSERT(queue);
	WINPR_ASSERT(event);

	if ((queue->count < 1) || (event->type != EVENT_TYPE_CURSOR))
		return FALSE;

	const ANDROID_EVENT_CURSOR* cursor = (const ANDROID_EVENT_CURSOR*)event;
	if (cursor->flags != PTR_FLAGS_MOVE)
		return FALSE;

	ANDROID_EVENT* last = queue->events[queue->count - 1];
	if (!last || (last->type != EVENT_TYPE_CURSOR))
		return FALSE;

	ANDROID_EVENT_CURSOR* lastCursor = (ANDROID_EVENT_CURSOR*)last;
	if (lastCursor->flags != PTR_FLAGS_MOVE)
		return FALSE;

	lastCursor->x = cursor->x;
	lastCursor->y = cursor->y;
	return TRUE;
}

BOOL android_push_event(freerdp* inst, ANDROID_EVENT* event)
{
	if (!inst || !inst->context || !event)
		return FALSE;

	androidContext* aCtx = (androidContext*)inst->context;
	ANDROID_EVENT_QUEUE* queue = aCtx->event_queue;
	if (!queue)
		return FALSE;

	EnterCriticalSection(&queue->lock);

    if (event->type == EVENT_TYPE_TOUCH)
    {
        ANDROID_EVENT_TOUCH* incoming = (ANDROID_EVENT_TOUCH*)event;
        const LONG generation = InterlockedCompareExchange(&aCtx->ahTouchGeneration, 0, 0);
        if (incoming->generation != generation)
        {
            LeaveCriticalSection(&queue->lock);
            return FALSE;
        }
        /* Retired channel epochs cannot release current contacts; discard only
         * those stale events, never an UP/CANCEL from the current gesture. */
        for (size_t i = 0; i < queue->count;)
        {
            ANDROID_EVENT* old = queue->events[i];
            if (old->type == EVENT_TYPE_TOUCH && ((ANDROID_EVENT_TOUCH*)old)->generation != generation)
            {
                android_event_free(old);
                queue->count--;
                memmove(&queue->events[i], &queue->events[i + 1],
                        (queue->count - i) * sizeof(*queue->events));
            }
            else i++;
        }
        size_t pending = 0;
        BOOL cancelPending = FALSE;
        for (size_t i = 0; i < queue->count; i++)
        {
            if (queue->events[i]->type != EVENT_TYPE_TOUCH) continue;
            pending++;
            ANDROID_EVENT_TOUCH* old = (ANDROID_EVENT_TOUCH*)queue->events[i];
            if (old->generation == incoming->generation)
            {
                if (old->action == 0) cancelPending = FALSE;
                else if (old->action == 4) cancelPending = TRUE;
            }
        }
        if (incoming->action == 4 && cancelPending)
        {
            LeaveCriticalSection(&queue->lock);
            android_event_free(event);
            return TRUE;
        }
        if (incoming->action == 1 && queue->count)
        {
            ANDROID_EVENT* tail = queue->events[queue->count - 1];
            if (tail->type == EVENT_TYPE_TOUCH)
            {
                ANDROID_EVENT_TOUCH* old = (ANDROID_EVENT_TOUCH*)tail;
                if (old->action == 1 && old->id == incoming->id && old->generation == incoming->generation)
                {
                    old->x = incoming->x; old->y = incoming->y;
                    LeaveCriticalSection(&queue->lock);
                    android_event_free(event);
                    return TRUE;
                }
            }
        }
        /* Leave room for 32 contact releases. Never evict a queued UP/CANCEL.
         * CANCEL_ALL is always accepted (and duplicate requests coalesce). */
        const size_t limit = (incoming->action == 2 || incoming->action == 3) ? 288 : 256;
        if (incoming->action != 4 && pending >= limit)
        {
            LeaveCriticalSection(&queue->lock);
            return FALSE; /* caller frees; Java requests cancel-all */
        }
    }

	if (android_coalesce_cursor_move(queue, event))
	{
		/* the queued move is still pending, no need to signal */
		LeaveCriticalSection(&queue->lock);
		android_event_free(event);
		return TRUE;
	}

	if (queue->count >= queue->size)
	{
		size_t new_size = queue->size;
		do
		{
			if (new_size >= SIZE_MAX - 128ull)
			{
				LeaveCriticalSection(&queue->lock);
				return FALSE;
			}

			new_size += 128ull;
		} while (new_size <= queue->count);
		void* new_events = realloc((void*)queue->events, sizeof(ANDROID_EVENT*) * new_size);

		if (!new_events)
		{
			LeaveCriticalSection(&queue->lock);
			return FALSE;
		}

		queue->events = (ANDROID_EVENT**)new_events;
		queue->size = new_size;
	}

	queue->events[queue->count++] = event;
	LeaveCriticalSection(&queue->lock);

	/* the queue owns the event now, the caller must not free it */
	if (!SetEvent(queue->isSet))
		WLog_WARN(TAG, "SetEvent failed");
	return TRUE;
}

WINPR_ATTR_NODISCARD
static ANDROID_EVENT* android_pop_event(ANDROID_EVENT_QUEUE* queue)
{
	ANDROID_EVENT* event = nullptr;

	WINPR_ASSERT(queue);

	if (queue->count < 1)
		return nullptr;

	event = queue->events[0];
	(queue->count)--;

	for (size_t i = 0; i < queue->count; i++)
	{
		queue->events[i] = queue->events[i + 1];
	}

	return event;
}

WINPR_ATTR_NODISCARD
static BOOL android_process_event(ANDROID_EVENT_QUEUE* queue, freerdp* inst)
{
	rdpContext* context;

	WINPR_ASSERT(queue);
	WINPR_ASSERT(inst);

	context = inst->context;
	WINPR_ASSERT(context);

	size_t touchProcessed = 0;
	for (;;)
	{
		BOOL rc = FALSE;
		androidContext* afc = (androidContext*)context;

		EnterCriticalSection(&queue->lock);
		ANDROID_EVENT* event = android_pop_event(queue);
		LeaveCriticalSection(&queue->lock);

		if (!event)
			break;

		switch (event->type)
		{
			case EVENT_TYPE_KEY:
			{
				ANDROID_EVENT_KEY* key_event = (ANDROID_EVENT_KEY*)event;

				rc = freerdp_input_send_keyboard_event(context->input, key_event->flags,
				                                       key_event->scancode);
			}
			break;

			case EVENT_TYPE_KEY_UNICODE:
			{
				ANDROID_EVENT_KEY* key_event = (ANDROID_EVENT_KEY*)event;

				rc = freerdp_input_send_unicode_keyboard_event(context->input, key_event->flags,
				                                               key_event->scancode);
			}
			break;

			case EVENT_TYPE_KEY_AS_UNICODE:
			{
				ANDROID_EVENT_KEY_AS_UNICODE* key_event = (ANDROID_EVENT_KEY_AS_UNICODE*)event;

				/* The Java side still sends key combinations as virtual keys, so for now no Ctrl,
				 * Alt or Win is in the mask here. */
				rc = freerdp_client_send_key_as_unicode(&afc->common, key_event->flags,
				                                        key_event->str, key_event->scancode,
				                                        key_event->modmask);
			}
			break;

			case EVENT_TYPE_TOUCH:
				touchProcessed++;
				android_process_touch(inst, (const ANDROID_EVENT_TOUCH*)event);
				rc = TRUE; /* unavailable touch must not disconnect the desktop */
				break;

			case EVENT_TYPE_CURSOR:
			{
				ANDROID_EVENT_CURSOR* cursor_event = (ANDROID_EVENT_CURSOR*)event;

				rc = freerdp_input_send_mouse_event(context->input, cursor_event->flags,
				                                    cursor_event->x, cursor_event->y);
			}
			break;

			case EVENT_TYPE_CLIPBOARD:
			{
				ANDROID_EVENT_CLIPBOARD* clipboard_event = (ANDROID_EVENT_CLIPBOARD*)event;
				const char* mimeType = clipboard_event->mimeType;
				UINT32 formatId = ClipboardRegisterFormat(afc->clipboard, mimeType);
				UINT32 size = clipboard_event->data_length;

				if (size)
					ClipboardSetData(afc->clipboard, formatId, clipboard_event->data, size);
				else
					ClipboardEmpty(afc->clipboard);

				rc = (android_cliprdr_send_client_format_list(afc->cliprdr) == CHANNEL_RC_OK);
			}
			break;

			case EVENT_TYPE_DISCONNECT:
			default:
				break;
		}

		android_event_free(event);

		if (!rc)
			return FALSE;
        if (touchProcessed >= 64)
        {
            EnterCriticalSection(&queue->lock);
            const BOOL pending = queue->count > 0;
            LeaveCriticalSection(&queue->lock);
            if (pending) (void)SetEvent(queue->isSet);
            break; /* service server channel/lifecycle events between batches */
        }
	}

	return TRUE;
}

HANDLE android_get_handle(freerdp* inst)
{
	androidContext* aCtx;

	if (!inst || !inst->context)
		return nullptr;

	aCtx = (androidContext*)inst->context;

	if (!aCtx->event_queue || !aCtx->event_queue->isSet)
		return nullptr;

	return aCtx->event_queue->isSet;
}

BOOL android_check_handle(freerdp* inst)
{
	androidContext* aCtx;

	if (!inst || !inst->context)
		return FALSE;

	aCtx = (androidContext*)inst->context;

	if (!aCtx->event_queue || !aCtx->event_queue->isSet)
		return FALSE;

	if (WaitForSingleObject(aCtx->event_queue->isSet, 0) == WAIT_OBJECT_0)
	{
		if (!ResetEvent(aCtx->event_queue->isSet))
			return FALSE;

		if (!android_process_event(aCtx->event_queue, inst))
			return FALSE;
	}

	return TRUE;
}

ANDROID_EVENT_KEY* android_event_key_new(int flags, UINT16 scancode)
{
	ANDROID_EVENT_KEY* event = (ANDROID_EVENT_KEY*)calloc(1, sizeof(ANDROID_EVENT_KEY));

	if (!event)
		return nullptr;

	event->type = EVENT_TYPE_KEY;
	event->flags = flags;
	event->scancode = scancode;
	return event;
}

static void android_event_key_free(ANDROID_EVENT_KEY* event)
{
	free(event);
}

ANDROID_EVENT_KEY* android_event_unicodekey_new(UINT16 flags, UINT16 key)
{
	ANDROID_EVENT_KEY* event;
	event = (ANDROID_EVENT_KEY*)calloc(1, sizeof(ANDROID_EVENT_KEY));

	if (!event)
		return nullptr;

	event->type = EVENT_TYPE_KEY_UNICODE;
	event->flags = flags;
	event->scancode = key;
	return event;
}

static void android_event_unicodekey_free(ANDROID_EVENT_KEY* event)
{
	free(event);
}

ANDROID_EVENT_KEY_AS_UNICODE* android_event_key_as_unicode_new(UINT16 flags, UINT32 scancode,
                                                               const WCHAR* wstr, size_t wlen,
                                                               UINT32 modmask)
{
	ANDROID_EVENT_KEY_AS_UNICODE* event =
	    (ANDROID_EVENT_KEY_AS_UNICODE*)calloc(1, sizeof(ANDROID_EVENT_KEY_AS_UNICODE));

	if (!event)
		return nullptr;

	event->type = EVENT_TYPE_KEY_AS_UNICODE;
	event->flags = flags;
	event->scancode = scancode;
	event->modmask = modmask;

	/* One character, at most a surrogate pair, fits str. Anything else leaves it empty, which
	 * tells freerdp_client_send_key_as_unicode to send the scancode. */
	if (wstr && (wlen > 0) && (wlen <= 2) &&
	    (ConvertWCharNToUtf8(wstr, wlen, event->str, ARRAYSIZE(event->str)) < 0))
		memset(event->str, 0, sizeof(event->str));
	return event;
}

static void android_event_key_as_unicode_free(ANDROID_EVENT_KEY_AS_UNICODE* event)
{
	free(event);
}

ANDROID_EVENT_CURSOR* android_event_cursor_new(UINT16 flags, UINT16 x, UINT16 y)
{
	ANDROID_EVENT_CURSOR* event;
	event = (ANDROID_EVENT_CURSOR*)calloc(1, sizeof(ANDROID_EVENT_CURSOR));

	if (!event)
		return nullptr;

	event->type = EVENT_TYPE_CURSOR;
	event->x = x;
	event->y = y;
	event->flags = flags;
	return event;
}

static void android_event_cursor_free(ANDROID_EVENT_CURSOR* event)
{
	free(event);
}

ANDROID_EVENT* android_event_disconnect_new(void)
{
	ANDROID_EVENT* event;
	event = (ANDROID_EVENT*)calloc(1, sizeof(ANDROID_EVENT));

	if (!event)
		return nullptr;

	event->type = EVENT_TYPE_DISCONNECT;
	return event;
}

static void android_event_disconnect_free(ANDROID_EVENT* event)
{
	free(event);
}

ANDROID_EVENT_CLIPBOARD* android_event_clipboard_new(const void* data, size_t data_length,
                                                     const char* mimeType)
{
	ANDROID_EVENT_CLIPBOARD* event;
	event = (ANDROID_EVENT_CLIPBOARD*)calloc(1, sizeof(ANDROID_EVENT_CLIPBOARD));

	if (!event)
		return nullptr;

	event->type = EVENT_TYPE_CLIPBOARD;
	event->mimeType = mimeType ? _strdup(mimeType) : nullptr;

	if (mimeType && !event->mimeType)
	{
		free(event);
		return nullptr;
	}

	if (data && data_length > 0)
	{
		const BOOL isText = !mimeType || strcmp(mimeType, "text/plain;charset=utf-8") == 0;
		/* Text data needs a null terminator; image data is stored as-is. */
		event->data = isText ? calloc(data_length + 1, sizeof(char)) : malloc(data_length);

		if (!event->data)
		{
			free(event->mimeType);
			free(event);
			return nullptr;
		}

		memcpy(event->data, data, data_length);
		event->data_length = isText ? data_length + 1 : data_length;
	}

	return event;
}

static void android_event_clipboard_free(ANDROID_EVENT_CLIPBOARD* event)
{
	if (event)
	{
		free(event->data);
		free(event->mimeType);
		free(event);
	}
}

BOOL android_event_queue_init(freerdp* inst)
{
	androidContext* aCtx = (androidContext*)inst->context;
	ANDROID_EVENT_QUEUE* queue;
	queue = (ANDROID_EVENT_QUEUE*)calloc(1, sizeof(ANDROID_EVENT_QUEUE));

	if (!queue)
	{
		WLog_ERR(TAG, "android_event_queue_init: memory allocation failed");
		return FALSE;
	}

	queue->size = 16;
	queue->count = 0;
	queue->isSet = CreateEventA(nullptr, TRUE, FALSE, nullptr);

	if (!queue->isSet)
	{
		free(queue);
		return FALSE;
	}

	queue->events = (ANDROID_EVENT**)calloc(queue->size, sizeof(ANDROID_EVENT*));

	if (!queue->events)
	{
		WLog_ERR(TAG, "android_event_queue_init: memory allocation failed");
		if (!CloseHandle(queue->isSet))
			WLog_WARN(TAG, "CloseHandle failed");
		free(queue);
		return FALSE;
	}

	if (!InitializeCriticalSectionAndSpinCount(&queue->lock, 4000))
	{
		WLog_ERR(TAG, "android_event_queue_init: failed to initialize lock");
		free((void*)queue->events);
		if (!CloseHandle(queue->isSet))
			WLog_WARN(TAG, "CloseHandle failed");
		free(queue);
		return FALSE;
	}

	aCtx->event_queue = queue;
	return TRUE;
}

void android_event_queue_uninit(freerdp* inst)
{
	androidContext* aCtx;
	ANDROID_EVENT_QUEUE* queue;

	if (!inst || !inst->context)
		return;

	aCtx = (androidContext*)inst->context;
	queue = aCtx->event_queue;

	if (queue)
	{
		aCtx->event_queue = nullptr;

		if (queue->isSet)
		{
			if (!CloseHandle(queue->isSet))
				WLog_WARN(TAG, "CloseHandle failed");
			queue->isSet = nullptr;
		}

		if (queue->events)
		{
			for (size_t i = 0; i < queue->count; i++)
				android_event_free(queue->events[i]);
			free((void*)queue->events);
			queue->events = nullptr;
			queue->size = 0;
			queue->count = 0;
		}

		DeleteCriticalSection(&queue->lock);
		free(queue);
	}
}

void android_event_free(ANDROID_EVENT* event)
{
	if (!event)
		return;

	switch (event->type)
	{
		case EVENT_TYPE_KEY:
			android_event_key_free((ANDROID_EVENT_KEY*)event);
			break;

		case EVENT_TYPE_KEY_UNICODE:
			android_event_unicodekey_free((ANDROID_EVENT_KEY*)event);
			break;

		case EVENT_TYPE_KEY_AS_UNICODE:
			android_event_key_as_unicode_free((ANDROID_EVENT_KEY_AS_UNICODE*)event);
			break;

		case EVENT_TYPE_TOUCH:
			free(event);
			break;

		case EVENT_TYPE_CURSOR:
			android_event_cursor_free((ANDROID_EVENT_CURSOR*)event);
			break;

		case EVENT_TYPE_DISCONNECT:
			android_event_disconnect_free((ANDROID_EVENT*)event);
			break;

		case EVENT_TYPE_CLIPBOARD:
			android_event_clipboard_free((ANDROID_EVENT_CLIPBOARD*)event);
			break;

		default:
			break;
	}
}
