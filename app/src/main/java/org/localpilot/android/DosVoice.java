package org.localpilot.android;

import android.content.Context;
import android.speech.tts.TextToSpeech;
import android.speech.tts.Voice;
import java.util.Set;
import java.util.function.Consumer;

final class DosVoice {
    private TextToSpeech tts;
    private boolean ready;
    private final Consumer<String> message;
    DosVoice(Context context,Consumer<String> message){
        this.message=message;
        tts=new TextToSpeech(context.getApplicationContext(),status->{
            if(tts==null||status!=TextToSpeech.SUCCESS) return;
            Set<Voice> voices=tts.getVoices();
            if(voices==null) return;
            for(Voice v:voices){
                if("ru".equals(v.getLocale().getLanguage())&&!v.isNetworkConnectionRequired()
                    && (v.getFeatures()==null || !v.getFeatures().contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED))
                    && tts.setVoice(v)==TextToSpeech.SUCCESS){
                    ready=true;
                    break;
                }
            }
        });
    }
    boolean available(){return ready && tts!=null && !tts.isSpeaking();}
    void speak(String text){
        if(!ready){message.accept("Проверьте наличие русского офлайн-голоса в настройках синтеза речи.");return;}
        if(tts.speak(text,TextToSpeech.QUEUE_FLUSH,null,"dos-ru")==TextToSpeech.ERROR)
            message.accept("Ошибка синтеза речи");
    }
    void stop(){ if(tts!=null) tts.stop(); }
    void close(){ stop(); if(tts!=null) tts.shutdown(); tts=null; ready=false; }
}
