cmake_minimum_required(VERSION 3.22.1)
project(llama_jni LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# Always optimise. Gradle passes Debug for debug APKs, and an unoptimised llama.cpp is unusably slow on a phone.
set(CMAKE_BUILD_TYPE Release CACHE STRING "" FORCE)
# -O3 and NDEBUG in every build type (an assert-heavy, unoptimised ggml is what made a reply take ~20 s), with the ARMv8.2 dot-product
# and half-precision instructions of the Cortex-A76 / A55 cores in the Dimensity 6080.
if(ANDROID_ABI STREQUAL "arm64-v8a")
  set(CMAKE_CXX_FLAGS "${CMAKE_CXX_FLAGS} -O3 -DNDEBUG -march=armv8.2-a+dotprod+fp16")
  set(CMAKE_C_FLAGS "${CMAKE_C_FLAGS} -O3 -DNDEBUG -march=armv8.2-a+dotprod+fp16")
else()
  set(CMAKE_CXX_FLAGS "${CMAKE_CXX_FLAGS} -O3 -DNDEBUG")
  set(CMAKE_C_FLAGS "${CMAKE_C_FLAGS} -O3 -DNDEBUG")
endif()
set(CMAKE_CXX_FLAGS_DEBUG "-O3 -DNDEBUG")
set(CMAKE_C_FLAGS_DEBUG "-O3 -DNDEBUG")

# One static library inside one small libllama_jni.so (no extra .so files, no models, nothing in assets/).
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_COMMON OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(LLAMA_CURL OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE OFF CACHE BOOL "" FORCE)
# Dimensity 6080 = Cortex-A76 / A55 cores: ARMv8.2-A with dot-product (fast int8 matmul for Q4_K_M) and fp16.
# GGML_OPENMP stays OFF: OpenMP's thread pool spins and stalls on Android's big.LITTLE cores.
if(ANDROID_ABI STREQUAL "arm64-v8a")
  set(GGML_CPU_ARM_ARCH "armv8.2-a+dotprod+fp16" CACHE STRING "" FORCE)
endif()

include(FetchContent)
FetchContent_Declare(
  llama
  GIT_REPOSITORY https://github.com/ggml-org/llama.cpp.git
  GIT_TAG        b7990
  GIT_SHALLOW    TRUE
)
FetchContent_MakeAvailable(llama)

add_library(llama_jni SHARED llama_jni.cpp)
target_compile_options(llama_jni PRIVATE -fvisibility=hidden -ffunction-sections -fdata-sections)
target_link_options(llama_jni PRIVATE -Wl,--gc-sections -Wl,--strip-all)
target_link_libraries(llama_jni PRIVATE llama log)
