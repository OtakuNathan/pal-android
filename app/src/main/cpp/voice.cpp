#include <jni.h>
#include <string>
#include <memory>
#include <vector>
#include <algorithm>
#include <thread>
#include <cmath>
#include <android/log.h>
#include "whisper.h"
extern "C" JNIEXPORT jlong JNICALL Java_dev_pal_android_Whisper_open(JNIEnv *e,jobject,jstring path) {
 whisper_log_set([](ggml_log_level,const char *text,void *) { __android_log_write(ANDROID_LOG_INFO,"PalWhisper",text); },nullptr);
 auto p=e->GetStringUTFChars(path,nullptr);auto params=whisper_context_default_params();params.use_gpu=false;
 auto ctx=whisper_init_from_file_with_params(p,params);e->ReleaseStringUTFChars(path,p);return reinterpret_cast<jlong>(ctx);
}
extern "C" JNIEXPORT void JNICALL Java_dev_pal_android_Whisper_close(JNIEnv *,jobject,jlong handle) { if(handle) whisper_free(reinterpret_cast<whisper_context*>(handle)); }
extern "C" JNIEXPORT jfloatArray JNICALL Java_dev_pal_android_Whisper_speech(JNIEnv *e,jobject,jfloatArray samples,jstring vad) {
 // Silero's tiny sequential frames do not benefit from a four-worker barrier.
 // Own its public context explicitly, without patching the upstream library.
 auto vp=whisper_vad_default_context_params();vp.n_threads=1;vp.use_gpu=false;
 auto model=e->GetStringUTFChars(vad,nullptr);if(!model) return nullptr;
 std::unique_ptr<whisper_vad_context,decltype(&whisper_vad_free)> detector(whisper_vad_init_from_file_with_params(model,vp),whisper_vad_free);
 e->ReleaseStringUTFChars(vad,model);
 if(!detector) { e->ThrowNew(e->FindClass("java/lang/IllegalStateException"),"VAD initialization failed");return nullptr; }
 auto input=e->GetFloatArrayElements(samples,nullptr);if(!input) return nullptr;
 const int length=e->GetArrayLength(samples);
 std::unique_ptr<whisper_vad_segments,decltype(&whisper_vad_free_segments)> segments(
     whisper_vad_segments_from_samples(detector.get(),whisper_vad_default_params(),input,length),whisper_vad_free_segments);
 std::vector<float> speech;
 if(segments) {
  const int count=whisper_vad_segments_n_segments(segments.get());speech.reserve(length);
  for(int i=0;i<count;i++) {
   // Public segment coordinates are centiseconds at the 16 kHz input rate.
   const int start=std::clamp(static_cast<int>(std::lround(whisper_vad_segments_get_segment_t0(segments.get(),i)*160.f)),0,length);
   const int end=std::clamp(static_cast<int>(std::lround(whisper_vad_segments_get_segment_t1(segments.get(),i)*160.f)),start,length);
   if(end>start) { if(!speech.empty()) speech.insert(speech.end(),1600,0.f);speech.insert(speech.end(),input+start,input+end); }
  }
 }
 e->ReleaseFloatArrayElements(samples,input,JNI_ABORT);
 if(!segments) { e->ThrowNew(e->FindClass("java/lang/IllegalStateException"),"VAD inference failed");return nullptr; }
 auto output=e->NewFloatArray(static_cast<jsize>(speech.size()));
 if(output && !speech.empty()) e->SetFloatArrayRegion(output,0,static_cast<jsize>(speech.size()),speech.data());
 return output;
}
extern "C" JNIEXPORT jstring JNICALL Java_dev_pal_android_Whisper_transcribeSpeech(JNIEnv *e,jobject,jlong handle,jfloatArray samples) {
 auto ctx=reinterpret_cast<whisper_context*>(handle);if(!ctx) return e->NewStringUTF("");
 const int length=e->GetArrayLength(samples);if(!length) return e->NewStringUTF("");
 auto input=e->GetFloatArrayElements(samples,nullptr);if(!input) return nullptr;
 auto p=whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
 p.n_threads=std::min(4u,std::max(1u,std::thread::hardware_concurrency()));p.language="zh";p.translate=false;p.no_context=true;
 p.print_progress=false;p.print_realtime=false;p.print_timestamps=false;p.single_segment=false;
 p.initial_prompt="Hey Pal, OVER.";p.vad=false;
 int result=whisper_full(ctx,p,input,length);
 e->ReleaseFloatArrayElements(samples,input,JNI_ABORT);
 if(result!=0) { e->ThrowNew(e->FindClass("java/lang/IllegalStateException"),"Whisper inference failed");return nullptr; }
 std::string text;for(int i=0;i<whisper_full_n_segments(ctx);i++) text+=whisper_full_get_segment_text(ctx,i);
 return e->NewStringUTF(text.c_str());
}
