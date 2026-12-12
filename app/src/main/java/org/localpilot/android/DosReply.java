package org.localpilot.android;

import java.util.Locale;

final class DosReply {
    private String previous="", lastReply="";
    private long next;
    boolean accept(String phrase,long now){
        String key=phrase.trim().toLowerCase(Locale.ROOT);
        if(now<next || key.length()<8 || key.equals(previous) || !key.contains(" ")) return false;
        previous=key;
        next=now+18000;
        return true;
    }
    static boolean fresh(long start,long now,String original,String latest){
        return now>=start && now-start<12000 && original.equals(latest);
    }
    static boolean russian(String answer,String phrase){
        String a=answer.trim().toLowerCase(Locale.ROOT);
        if(a.length()<9 || a.length()>120 || !a.matches("[а-яё ,.!?—…-]+") ||
           !a.matches(".*[.!?…]$") || phrase.toLowerCase(Locale.ROOT).contains(a.replaceAll("[.!?…]+$",""))) return false;
        String source=" "+phrase.toLowerCase(Locale.ROOT).replaceAll("[^а-яё]+"," ").trim()+" ";
        String normalized=a.replaceAll("[^а-яё]+"," ").trim();
        if(normalized.contains(source.trim()) || !a.endsWith("?") ||
            (" "+normalized+" ").matches(".* (я|мне|меня|мой|видел|слышал) .*")) return false;
        int overlap=0, meaningful=0;
        for(String word:normalized.split(" ")){
            if(word.length()<4) continue;
            meaningful++;
            if(source.contains(" "+word+" ")) overlap++;
        }
        if(meaningful<2 || overlap*2>=meaningful) return false;
        String[] parts=a.split("\\s+");
        if(parts.length<3 || parts.length>18) return false;
        for(int i=1;i<parts.length;i++) if(parts[i].equals(parts[i-1])) return false;
        return true;
    }
    String choose(String phrase,String answer){
        String a=answer.trim();
        if(!russian(a,phrase)){
            String s=" "+phrase.toLowerCase(Locale.ROOT)+" ";
            if(s.contains(" побед")||s.contains(" выигра")) a="А какой момент решил исход?";
            else if(s.contains(" атак")||s.contains(" напад")) a="Интересно, чем ответит соперник?";
            else if(s.contains(" проигра")||s.contains(" ошиб")) a="Где ещё можно было повернуть игру?";
            else if(s.contains(" почему ")) a="Давай разберём, с чего всё началось.";
            else if(s.contains(" карт") && s.contains(" чат ")) a="Чат, вы бы выбрали эту карту ещё раз?";
            else if(s.contains(" подожд")||s.contains(" ждём")) a="Чего ждём, удобного момента?";
            else if(s.contains(" защит")||s.contains(" оборон")) a="А где сейчас слабое место в обороне?";
            else if(s.contains(" ресурс")||s.contains(" минерал")) a="На что лучше потратить запас?";
            else if(s.contains(" чат ")) a="Чат, какие у вас версии?";
            else return "";
        }
        if(lastReply.equalsIgnoreCase(a)) return "";
        lastReply=a;
        return a;
    }
}
