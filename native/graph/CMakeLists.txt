cmake_minimum_required(VERSION 3.22)
project(bonsai_graph LANGUAGES C CXX)
set(BUILD_SHARED_LIBS ON)
set(LLAMA_VERSION "b12774")
set(LLAMA_BUILD_COMMIT "b12774")
add_library(ggml INTERFACE)
target_include_directories(ggml INTERFACE "${LLAMA_SRC}/ggml/include")
target_compile_definitions(ggml INTERFACE GGML_SHARED GGML_BACKEND_SHARED GGML_USE_CPU GGML_USE_HEXAGON GGML_USE_OPENCL)
foreach(lib ggml ggml-base ggml-cpu ggml-hexagon ggml-opencl ggml-rpc)
  target_link_libraries(ggml INTERFACE "${PUBLIC_RUNTIME}/lib${lib}.so")
endforeach()
include("${LLAMA_SRC}/cmake/common.cmake")
add_subdirectory("${LLAMA_SRC}/src" llama)
# Keep source locations independent of the checkout and extraction directory.
target_compile_options(llama PRIVATE
    "-ffile-prefix-map=${LLAMA_SRC}=llama.cpp"
    "-ffile-prefix-map=${CMAKE_BINARY_DIR}=build"
    "-ffile-prefix-map=${CMAKE_ANDROID_NDK}=ndk")
target_link_options(llama PRIVATE "-Wl,--strip-debug")
