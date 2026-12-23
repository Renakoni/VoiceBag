cmake_minimum_required(VERSION 3.22.1)
project(voicebox_indextts LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
set(AUDIOCPP_MODEL_SET custom CACHE STRING "")
set(AUDIOCPP_MODELS index_tts2 CACHE STRING "")
set(AUDIOCPP_DEPLOYMENT_BUILD ON CACHE BOOL "")
set(AUDIOCPP_BUILD_SERVER_FRONTENDS OFF CACHE BOOL "")
set(ENGINE_ENABLE_NATIVE_CPU OFF CACHE BOOL "")
set(ENGINE_ENABLE_LLAMAFILE OFF CACHE BOOL "")
set(ENGINE_ENABLE_OPENMP OFF CACHE BOOL "")
set(GGML_OPENMP OFF CACHE BOOL "")
set(GGML_NATIVE OFF CACHE BOOL "")
set(BUILD_SHARED_LIBS OFF CACHE BOOL "")
add_subdirectory("${AUDIOCPP}" audio_cpp EXCLUDE_FROM_ALL)

# Build only the speech generator. Its reference embeddings come from the mobile encoders.
find_package(Git REQUIRED)
set(PATCH "${CMAKE_CURRENT_SOURCE_DIR}/../patches/speech-only.patch")
set_property(DIRECTORY APPEND PROPERTY CMAKE_CONFIGURE_DEPENDS "${PATCH}")
configure_file("${AUDIOCPP}/src/models/index_tts2/gpt.cpp" gpt.cpp COPYONLY)
execute_process(COMMAND "${GIT_EXECUTABLE}" apply --no-index "${PATCH}"
    WORKING_DIRECTORY "${CMAKE_CURRENT_BINARY_DIR}" COMMAND_ERROR_IS_FATAL ANY)
set_property(TARGET engine_model_index_tts2 PROPERTY SOURCES
    "${CMAKE_CURRENT_BINARY_DIR}/gpt.cpp"
    "${AUDIOCPP}/src/models/index_tts2/audio_features.cpp"
    "${AUDIOCPP}/src/models/index_tts2/tokenizer_text.cpp")

# audio.cpp loads libsoxr by its own SONAME for the reference frontend.
set(SOXR "${CMAKE_CURRENT_SOURCE_DIR}/../../../core/src/main/cpp/third_party/soxr")
add_library(soxr SHARED
    "${SOXR}/soxr.c" "${SOXR}/data-io.c" "${SOXR}/dbesi0.c" "${SOXR}/filter.c"
    "${SOXR}/fft4g64.c" "${SOXR}/cr.c" "${SOXR}/cr32.c" "${SOXR}/fft4g32.c")
target_compile_definitions(soxr PRIVATE SOXR_LIB=1 WITH_OPENMP=0 WITH_AVFFT=0)
target_link_libraries(soxr PRIVATE m)

add_library(indextts_features SHARED features.cpp)
add_library(voicebox_indextts SHARED bridge.cpp mnn_graph.cpp)
target_include_directories(voicebox_indextts PRIVATE "${MNN_INCLUDE}" "${ORT_INCLUDE}")
target_compile_options(voicebox_indextts PRIVATE -ffp-contract=off -fvisibility=hidden)
target_link_options(voicebox_indextts PRIVATE -Wl,--exclude-libs,ALL)
target_link_libraries(voicebox_indextts PRIVATE engine_runtime ggml
    "${RUNTIME}/libMNN.so" "${RUNTIME}/libonnxruntime.so" -Wl,--no-as-needed soxr -Wl,--as-needed log dl)
