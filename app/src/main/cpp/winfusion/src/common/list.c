#include <common/list.h>
#include <stddef.h>

void list_Init(list_t *list)
{
    list->prev = list;
    list->next = list;
}

void list_Insert(list_t *list, list_t *elm) {
    elm->prev = list;
    elm->next = list->next;
    list->next = elm;
    elm->next->prev = elm;
}

void list_Remove(list_t *elm) {
    elm->prev->next = elm->next;
    elm->next->prev = elm->prev;
    elm->next = NULL;
    elm->prev = NULL;
}

int list_Length(const list_t *list) {
    struct my_list *e;
    int count;

    count = 0;
    e = list->next;
    while (e != list) {
        e = e->next;
        count++;
    }

    return count;
}

bool list_Empty(const list_t *list) {
    return list->next == list;
}

void list_Insert_List(list_t *list, list_t *other)
{
    if (list_Empty(other))
        return;

    other->next->prev = list;
    other->prev->next = list->next;
    list->next->prev = other->prev;
    list->next = other->next;
}
