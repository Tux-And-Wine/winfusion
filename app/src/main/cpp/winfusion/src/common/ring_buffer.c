#include <common/ring_buffer.h>
#include <string.h>

void rb_Init(ring_buffer_t *rb, void *buffer, uint32_t capacity, uint32_t elm_size) {
    __atomic_store_n(&rb->head, 0, __ATOMIC_RELAXED);
    __atomic_store_n(&rb->tail, 0, __ATOMIC_RELAXED);
    rb->capacity = capacity;
    rb->elm_size = elm_size;
    rb->buffer = buffer;
}

bool rb_Empty(const ring_buffer_t *rb) {
    uint32_t head = __atomic_load_n(&rb->head, __ATOMIC_ACQUIRE);
    uint32_t tail = __atomic_load_n(&rb->tail, __ATOMIC_RELAXED);

    return head == tail;
}

bool rb_Full(const ring_buffer_t *rb) {
    uint32_t head = __atomic_load_n(&rb->head, __ATOMIC_RELAXED);
    uint32_t tail = __atomic_load_n(&rb->tail, __ATOMIC_ACQUIRE);

    return (head + 1) % rb->capacity == tail;
}

bool rb_Push(ring_buffer_t *rb, const void *data) {
    uint32_t head = __atomic_load_n(&rb->head, __ATOMIC_RELAXED);
    uint32_t next = (head + 1) % rb->capacity;

    if (next == __atomic_load_n(&rb->tail, __ATOMIC_ACQUIRE))
        return false;

    memcpy((uint8_t *) rb->buffer + (head * rb->elm_size), data, rb->elm_size);
    __atomic_store_n(&rb->head, next, __ATOMIC_RELEASE);

    return true;
}

bool rb_Pop(ring_buffer_t *rb, void *data) {
    uint32_t tail = __atomic_load_n(&rb->tail, __ATOMIC_RELAXED);

    if (__atomic_load_n(&rb->head, __ATOMIC_ACQUIRE) == tail)
        return false;

    memcpy(data, (uint8_t *) rb->buffer + (tail * rb->elm_size), rb->elm_size);
    __atomic_store_n(&rb->tail, (tail + 1) % rb->capacity, __ATOMIC_RELEASE);

    return true;
}
