#ifndef WINFUSION_RING_BUFFER_H
#define WINFUSION_RING_BUFFER_H

#include <stdbool.h>
#include <stdint.h>

typedef struct {
     uint32_t head;
     uint32_t tail;
     uint32_t capacity;
     uint32_t elm_size;
     void *buffer;
} ring_buffer_t;

void rb_Init(ring_buffer_t *rb, void *buffer, uint32_t capacity, uint32_t elm_size);

bool rb_Empty(const ring_buffer_t *rb);

bool rb_Full(const ring_buffer_t *rb);

bool rb_Push(ring_buffer_t *rb, const void *data);

bool rb_Pop(ring_buffer_t *rb, void *data);

#endif
