#include <jni.h>
#include <string>
#include <android/log.h>
#include "whisper.h"
extern "C" JNIEXPORT jlong JNICALL Java_dev_pal_android_Whisper_open(JNIEnv *e,jobject,jstring path) {
 whisper_log_set([](ggml_log_level,const char *text,void *) { __android_log_write(ANDROID_LOG_INFO,"PalWhisper",text); },nullptr);
 auto p=e->GetStringUTFChars(path,nullptr);auto params=whisper_context_default_params();params.use_gpu=false;
 auto ctx=whisper_init_from_file_with_params(p,params);e->ReleaseStringUTFChars(path,p);return reinterpret_cast<jlong>(ctx);
}
extern "C" JNIEXPORT void JNICALL Java_dev_pal_android_Whisper_close(JNIEnv *,jobject,jlong handle) { if(handle) whisper_free(reinterpret_cast<whisper_context*>(handle)); }
extern "C" JNIEXPORT jstring JNICALL Java_dev_pal_android_Whisper_transcribe(JNIEnv *e,jobject,jlong handle,jfloatArray samples,jstring vad) {
 auto ctx=reinterpret_cast<whisper_context*>(handle);if(!ctx) return e->NewStringUTF("");
 auto p=whisper_full_default_params(WHISPER_SAMPLING_GREEDY);p.n_threads=4;p.language="zh";p.translate=false;p.no_context=true;
 p.print_progress=false;p.print_realtime=false;p.print_timestamps=false;p.single_segment=false;
 auto model=e->GetStringUTFChars(vad,nullptr);p.vad=true;p.vad_model_path=model;
 auto input=e->GetFloatArrayElements(samples,nullptr);int result=whisper_full(ctx,p,input,e->GetArrayLength(samples));
 e->ReleaseFloatArrayElements(samples,input,JNI_ABORT);e->ReleaseStringUTFChars(vad,model);
 if(result!=0) { e->ThrowNew(e->FindClass("java/lang/IllegalStateException"),"Whisper inference failed");return nullptr; }
 std::string text;if(result==0) for(int i=0;i<whisper_full_n_segments(ctx);i++) text+=whisper_full_get_segment_text(ctx,i);
 return e->NewStringUTF(text.c_str());
}
