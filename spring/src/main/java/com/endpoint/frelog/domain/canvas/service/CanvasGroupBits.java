package com.endpoint.frelog.domain.canvas.service;

import com.endpoint.frelog.domain.canvas.dto.CanvasDocument;
import java.util.*;

/** Native long masks include bit 63; test overlap with != 0, never > 0. */
public final class CanvasGroupBits {
 public static final int MAX_GROUPS=64,READ=1,WRITE=2,EXECUTE=4;
 private final Map<String,Long> bits=new HashMap<>();
 private final Map<Object,Long> masks=new HashMap<>();
 public final boolean valid;
 public CanvasGroupBits(CanvasDocument doc){
  var groups=doc.getInnerGroup();valid=groups!=null&&!groups.isEmpty()&&groups.size()<=64;
  if(!valid)return;
  long used=0;var saved=doc.getGroupBits();
  for(String name:new TreeSet<>(groups.keySet()))if(saved!=null&&saved.get(name)!=null){int index=saved.get(name);if(index>=0&&index<64&&(used&(1L<<index))==0){bits.put(name,1L<<index);used|=1L<<index;}}
  for(String name:new TreeSet<>(groups.keySet()))if(!bits.containsKey(name))for(int index=0;index<64;index++)if((used&(1L<<index))==0){bits.put(name,1L<<index);used|=1L<<index;break;}
 }
 public long mask(Collection<String> groups){long result=0;if(groups!=null)for(String group:groups)result|=bits.getOrDefault(group,0L);return result;}
 public long permissionMask(Object permission){
  if(permission instanceof String name)return bits.getOrDefault(name,0L);
  if(permission==null)return 0;
  var cached=masks.get(permission);if(cached!=null)return cached;
  long result=0;
  if(permission instanceof Collection<?> groups)for(Object group:groups)if(group instanceof String name)result|=bits.getOrDefault(name,0L);
  if(permission instanceof Map<?,?> groups)for(var entry:groups.entrySet())if(Boolean.TRUE.equals(entry.getValue())||(entry.getValue() instanceof Number n&&n.doubleValue()>0))result|=bits.getOrDefault(entry.getKey(),0L);
  if(masks.size()>=2048)masks.clear();masks.put(permission,result);return result;
 }
 public static long policyBits(Object policy){
  if(policy instanceof Number n){long value=n.longValue();return (n instanceof Integer||n instanceof Long)&&(value&READ)!=0?value:0;}
  if(!(policy instanceof Map<?,?> p)||!Boolean.TRUE.equals(p.get("read")))return 0;
  long bits=0;
  for(String key:CAPABILITIES){
   long bit=capabilityBit(key);
   if(p.get(key) instanceof Boolean value&&value!=(bit>=8&&bit<=64))bits|=bit;
  }
  return bits;
 }
 public static final List<String> CAPABILITIES=List.of("read","write","execute","create","delete","chat","agent_create","name","description");
 public static long capabilityBit(String name){
  int i=CAPABILITIES.indexOf(name);
  return i<0?0:1L<<i;
 }
 // Bits 3..6 restrict legacy defaults, so masks 1,3,5,7 retain their meaning.
 public static boolean permits(long bits,String name){
  if((bits&READ)==0)return false;
  long bit=capabilityBit(name);
  if(bit>=8&&bit<=64)return (bits&bit)==0&&(bit==64||(bits&WRITE)!=0);
  return (bits&bit)!=0;
 }
}
