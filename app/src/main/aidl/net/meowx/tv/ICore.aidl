package net.meowx.tv;

/** 界面进程调内核进程。进出都是 JSON 文本；成功 {"data":…}，失败 {"error":"…"}。会阻塞，别在主线程上调。 */
interface ICore {
    String call(String method, String args);
}
