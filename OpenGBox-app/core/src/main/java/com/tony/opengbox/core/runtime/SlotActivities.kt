package com.tony.opengbox.core.runtime

/**
 * 16 个"槽位进程入口页"。
 *
 * 每个类都在 `core/src/main/AndroidManifest.xml` 里声明了 `android:process=":gN"`，
 * 内容完全继承 [ProxyActivity]；存在的唯一理由是**让 Android 把 guest 跑在独立进程**。
 *
 * 之所以不用"一个类 + 多个 manifest `<activity-alias>`"：alias 不能改 `android:process`。
 * 数量与 [SlotProcesses.COUNT] 必须一致。
 */
class Slot1Activity : ProxyActivity()

class Slot2Activity : ProxyActivity()

class Slot3Activity : ProxyActivity()

class Slot4Activity : ProxyActivity()

class Slot5Activity : ProxyActivity()

class Slot6Activity : ProxyActivity()

class Slot7Activity : ProxyActivity()

class Slot8Activity : ProxyActivity()

class Slot9Activity : ProxyActivity()

class Slot10Activity : ProxyActivity()

class Slot11Activity : ProxyActivity()

class Slot12Activity : ProxyActivity()

class Slot13Activity : ProxyActivity()

class Slot14Activity : ProxyActivity()

class Slot15Activity : ProxyActivity()

class Slot16Activity : ProxyActivity()
