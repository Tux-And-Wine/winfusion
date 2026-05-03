#ifndef WINFUSION_TYPES_H
#define WINFUSION_TYPES_H

#if __STDC_VERSION__ >= 202311L
#define TYPEOF(expr) typeof(expr)
#else
#define TYPEOF(expr) __typeof__(expr)
#endif

#define container_of(ptr, sample, member)            \
	(TYPEOF(sample))((char *)(ptr) -                 \
			     offsetof(TYPEOF(*sample), member))

#endif
