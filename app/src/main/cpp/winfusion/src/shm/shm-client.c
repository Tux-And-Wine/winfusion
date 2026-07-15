#include <shm/shm-client.h>

CLIENT_REQUEST_SIZE_TYPE get_request_size(const void *request) {
    const uint8_t *bytes = request;

    if (!bytes)
        return CLIENT_REQUEST_SIZE_INVALID;
    return (CLIENT_REQUEST_SIZE_TYPE) bytes[CLIENT_REQUEST_SIZE_OFFSET] |
           ((CLIENT_REQUEST_SIZE_TYPE) bytes[CLIENT_REQUEST_SIZE_OFFSET + 1] << 8);
}

void set_request_size(void *request, CLIENT_REQUEST_SIZE_TYPE size) {
    uint8_t *bytes = request;

    if (!bytes)
        return;
    bytes[CLIENT_REQUEST_SIZE_OFFSET] = size & 0xff;
    bytes[CLIENT_REQUEST_SIZE_OFFSET + 1] = size >> 8;
}

CLIENT_REQUEST_VERSION_TYPE get_request_version(const void *request) {
    const uint8_t *bytes = request;

    if (!bytes)
        return CLIENT_REQUEST_VERSION_INVALID;
    return bytes[CLIENT_REQUEST_VERSION_OFFSET];
}

void set_request_version(void *request, CLIENT_REQUEST_VERSION_TYPE version) {
    uint8_t *bytes = request;

    if (bytes)
        bytes[CLIENT_REQUEST_VERSION_OFFSET] = version;
}

CLIENT_REQUEST_TYPE_TYPE get_request_type(const void *request) {
    const uint8_t *bytes = request;

    if (!bytes)
        return CLIENT_REQUEST_TYPE_INVALID;
    return (CLIENT_REQUEST_TYPE_TYPE) bytes[CLIENT_REQUEST_TYPE_OFFSET] |
           ((CLIENT_REQUEST_TYPE_TYPE) bytes[CLIENT_REQUEST_TYPE_OFFSET + 1] << 8);
}

void set_request_type(void *request, CLIENT_REQUEST_TYPE_TYPE type) {
    uint8_t *bytes = request;

    if (!bytes)
        return;
    bytes[CLIENT_REQUEST_TYPE_OFFSET] = type & 0xff;
    bytes[CLIENT_REQUEST_TYPE_OFFSET + 1] = type >> 8;
}
