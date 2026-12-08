#define _GNU_SOURCE
#include <dlfcn.h>
#include <stddef.h>
#include <string.h>

typedef void GstStructure;
typedef void GValue;
typedef const char *(*str_fn_t)(const GstStructure *, const char *);
typedef const GValue *(*val_fn_t)(const GstStructure *, const char *);

const char *gst_structure_get_string(const GstStructure *s, const char *field) {
    static str_fn_t real_str = NULL;
    if (!real_str) real_str = (str_fn_t)dlsym(RTLD_NEXT, "gst_structure_get_string");
    const char *res = real_str(s, field);
    if (!res && field && strcmp(field, "device.path") == 0) {
        res = real_str(s, "api.v4l2.path");
    }
    return res;
}

const GValue *gst_structure_get_value(const GstStructure *s, const char *field) {
    static val_fn_t real_val = NULL;
    if (!real_val) real_val = (val_fn_t)dlsym(RTLD_NEXT, "gst_structure_get_value");
    const GValue *res = real_val(s, field);
    if (!res && field && strcmp(field, "device.path") == 0) {
        res = real_val(s, "api.v4l2.path");
    }
    return res;
}
