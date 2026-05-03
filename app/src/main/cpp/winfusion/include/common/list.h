#ifndef WINFUSION_LIST_H
#define WINFUSION_LIST_H

#include <stdbool.h>
#include <common/types.h>

typedef struct my_list {
    struct my_list *prev;
    struct my_list *next;
} list_t;

void list_Init(list_t *list);

void list_Insert(list_t *list, list_t *elm);

void list_Remove(list_t *list);

int list_Length(const list_t *list);

bool list_Empty(const list_t *list);

void list_Insert_List(list_t *list, list_t *other);

#define list_for_each(pos, head, member)                    \
    for (pos = container_of((head)->next, pos, member);     \
    &pos->member != (head);                                 \
    pos = container_of(pos->member.next, pos, member))

#define list_for_each_safe(pos, tmp, head, member)              \
    for (pos = container_of((head)->next, pos, member),         \
        tmp = container_of((pos)->member.next, tmp, member);    \
        &pos->member != (head);                                 \
        pos = tmp,                                              \
        tmp = container_of(pos->member.next, tmp, member))

#endif
