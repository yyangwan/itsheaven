package cn.chongtayisheng.common.id;

import java.util.UUID;

@FunctionalInterface
public interface IdGenerator {
    UUID next();
}

