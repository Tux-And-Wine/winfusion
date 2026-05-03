#include <common/ring_buffer.h>
#include <string.h>

void rb_Init(ring_buffer_t *rb, void *buffer, uint32_t capacity, uint32_t elm_size) {
    rb->head = 0;
    rb->tail = 0;
    rb->capacity = capacity;
    rb->elm_size = elm_size;
    rb->buffer = buffer;
}

bool rb_Empty(ring_buffer_t *rb) {
    return rb->head == rb->tail;
}

bool rb_Full(ring_buffer_t *rb) {
    return (rb->head + 1) % rb->capacity == rb->tail;
}

bool rb_Push(ring_buffer_t *rb, const void *data) {
    uint32_t next = (rb->head + 1 ) % rb->capacity;
    if (next == rb->tail)
        return false;

    memcpy((uint8_t *) rb->buffer + (rb->head * rb->elm_size), data, rb->elm_size);
    rb->head = next;

    return true;
}

bool rb_Pop(ring_buffer_t *rb, void *data) {
    if (rb->head == rb->tail)
        return false;

    memcpy(data, (uint8_t *) rb->buffer + (rb->tail * rb->elm_size), rb->elm_size);
    rb->tail = (rb->tail + 1) % rb->capacity;

    return true;
}
