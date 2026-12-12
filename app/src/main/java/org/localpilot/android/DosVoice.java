package org.localpilot.android;

import android.content.Context;
import android.speech.tts.TextToSpeech;
import android.speech.tts.Voice;
import java.util.Set;
import java.util.function.Consumer;

final class DosVoice {
    private TextToSpeech tts;
    private volatile boolean ready;
    private final java.util.concurrent.atomic.AtomicInteger started=new java.util.concurrent.atomic.AtomicInteger();
    private final java.util.concurrent.atomic.AtomicInteger done=new java.util.concurrent.atomic.AtomicInteger();
    private final java.util.concurrent.atomic.AtomicInteger errors=new java.util.concurrent.atomic.AtomicInteger();
    String stats(){return ready?"TTS · старт "+started+" · конец "+done+" · ошибки "+errors:"Офлайн-голос не готов";}
    private final Consumer<String> message;
    DosVoice(Context context,Consumer<String> message){
        this.message=message;
        tts=new TextToSpeech(context.getApplicationContext(),status->{
            if(tts==null||status!=TextToSpeech.SUCCESS) return;
            tts.setAudioAttributes(new android.media.AudioAttributes.Builder()
                .setUsage(android.media.AudioAttributes.USAGE_ASSISTANT)
                .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH)
                .setAllowedCapturePolicy(android.media.AudioAttributes.ALLOW_CAPTURE_BY_NONE).build());
            Set<Voice> voices=tts.getVoices();
            if(voices==null) return;
            for(Voice v:voices){
                if("ru".equals(v.getLocale().getLanguage())&&!v.isNetworkConnectionRequired()
                    && (v.getFeatures()==null || !v.getFeatures().contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED))
                    && tts.setVoice(v)==TextToSpeech.SUCCESS){
                    tts.setOnUtteranceProgressListener(new android.speech.tts.UtteranceProgressListener(){
                        public void onStart(String id){started.incrementAndGet();}
                        public void onDone(String id){done.incrementAndGet();}
                        public void onError(String id){errors.incrementAndGet();}
                    });
                    ready=true;
                    break;
                }
            }
        });
    }
    boolean available(){return ready && tts!=null && !tts.isSpeaking();}
    boolean speak(String text){
        if(!ready){message.accept("Проверьте наличие русского офлайн-голоса в настройках синтеза речи.");return false;}
        if(tts.speak(text,TextToSpeech.QUEUE_FLUSH,null,"dos-ru")!=TextToSpeech.SUCCESS){
            errors.incrementAndGet(); message.accept("Ошибка синтеза речи");
            return false;
        }
        return true;
    }
    void stop(){ if(tts!=null) tts.stop(); }
    void close(){ stop(); if(tts!=null) tts.shutdown(); tts=null; ready=false; }
}
