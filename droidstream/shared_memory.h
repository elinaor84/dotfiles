#include <fcntl.h>
#include <string.h>
#include <sys/mman.h>
#include <unistd.h>

/// Makes a new piece of shared memory that holds a copy of these bytes. Returns whether that worked.
static inline int share_copy(const char *name, const void *bytes, size_t size) {
  int file = shm_open(name, O_RDWR | O_CREAT | O_EXCL, 0600);
  if (file < 0) return 0;
  void *memory = ftruncate(file, size) == 0 ? mmap(0, size, PROT_WRITE, MAP_SHARED, file, 0) : MAP_FAILED;
  close(file);
  if (memory == MAP_FAILED) {
    shm_unlink(name);
    return 0;
  }
  memcpy(memory, bytes, size);
  munmap(memory, size);
  return 1;
}
