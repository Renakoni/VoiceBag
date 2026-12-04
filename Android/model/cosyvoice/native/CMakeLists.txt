cmake_minimum_required(VERSION 3.28)
project(voicebox_cosyvoice LANGUAGES C CXX)

set(BUILD_SHARED_LIBS OFF CACHE BOOL "")
set(COSYVOICE_NO_AUDIO ON CACHE BOOL "")
set(COSYVOICE_NO_FRONTEND ON CACHE BOOL "")
set(COSYVOICE_NO_ICU ON CACHE BOOL "")
add_subdirectory("${COSYVOICE_SOURCE_DIR}" cosyvoice EXCLUDE_FROM_ALL)

add_library(cosyvoice_probe SHARED device_probe.cpp)
target_link_libraries(cosyvoice_probe PRIVATE dl)

add_library(voicebox_cosyvoice SHARED android_synthesis.cpp acoustic_pipeline.cpp streaming_synthesis.cpp
    reference_voice.cpp "${COSYVOICE_SOURCE_DIR}/src/cosyvoice-frontend.cpp"
    "${COSYVOICE_SOURCE_DIR}/src/cosyvoice-audio.cpp")
target_compile_features(voicebox_cosyvoice PRIVATE cxx_std_20)
target_compile_definitions(voicebox_cosyvoice PRIVATE COSYVOICE_NO_SIMD)
target_include_directories(voicebox_cosyvoice PRIVATE "${COSYVOICE_SOURCE_DIR}/src"
    "${COSYVOICE_SOURCE_DIR}/common" "${COSYVOICE_SOURCE_DIR}/vendor/miniaudio"
    "${COSYVOICE_ORT_INCLUDE}" "${COSYVOICE_MNN_INCLUDE}")
target_link_libraries(voicebox_cosyvoice PRIVATE cosyvoice common ggml log dl
    "${COSYVOICE_ORT_LIBRARY}" "${COSYVOICE_MNN_LIBRARY}")
