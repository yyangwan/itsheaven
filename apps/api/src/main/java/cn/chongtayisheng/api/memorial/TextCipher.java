package cn.chongtayisheng.api.memorial;

public interface TextCipher {
    byte[] encrypt(String value);

    String decrypt(byte[] value);
}

