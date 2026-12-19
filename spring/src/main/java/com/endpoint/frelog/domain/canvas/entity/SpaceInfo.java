package com.endpoint.frelog.domain.canvas.entity;

import com.endpoint.frelog.domain.loadbalancer.entity.RedisInfo;
import com.endpoint.frelog.domain.loadbalancer.entity.ServerInfo;

import java.time.LocalDateTime;

/**
 * Metadata contract of a collaborative document, implemented by {@link CanvasInfo}.
 */
public interface SpaceInfo {
    Integer getSpaceId();
    void setSpaceId(Integer id);
    RedisInfo getRedisInfo();
    void setRedisInfo(RedisInfo redisInfo);
    ServerInfo getCppServer();
    void setCppServer(ServerInfo cppServer);
    Boolean getIsCached();
    void setIsCached(Boolean isCached);
    String getServerIp();
    String getServerPort();
    String getRedisIp();
    String getRedisPort();
    LocalDateTime getCreatedAt();
    LocalDateTime getUpdatedAt();
    void updateCacheState(Boolean isCached, RedisInfo redisInfo, ServerInfo cppServer);
}
