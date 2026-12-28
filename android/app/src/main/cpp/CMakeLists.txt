cmake_minimum_required(VERSION 3.22.1)
project(rnnoise_jni C)

# RNNoise 0.2 (xiph, BSD-3): chỉ các file của thư viện, không có công cụ huấn luyện.
add_library(rnnoise_jni SHARED
    rnnoise_jni.c
    rnnoise/src/denoise.c
    rnnoise/src/rnn.c
    rnnoise/src/pitch.c
    rnnoise/src/kiss_fft.c
    rnnoise/src/celt_lpc.c
    rnnoise/src/nnet.c
    rnnoise/src/nnet_default.c
    rnnoise/src/parse_lpcnet_weights.c
    rnnoise/src/rnnoise_data.c
    rnnoise/src/rnnoise_tables.c
)

target_include_directories(rnnoise_jni PRIVATE rnnoise/include rnnoise/src)
target_compile_options(rnnoise_jni PRIVATE -O3 -Wno-unused-function)
target_link_libraries(rnnoise_jni m)
