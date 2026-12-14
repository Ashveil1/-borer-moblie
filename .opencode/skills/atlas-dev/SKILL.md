---
name: atlas-dev
description: Work on the Atlas Android personal-agent app in this repo. Use when building, testing, debugging, or releasing Atlas; adding/changing tools, providers, search, or device features; working with the root chroot-distro shell; or committing Atlas changes.
---

# Atlas Dev

โหลด `AGENTS.md` ที่ root ของ repo ก่อนเริ่มงานทุกครั้ง (กฎเหล็ก: ห้ามนำโค้ด Borer เก่ากลับมาใช้, ไฟล์ ≤ ~400 บรรทัด, ไม่มี EngagementGate/security mode) ไฟล์นี้สรุปขั้นตอนการทำงานให้ลงมือต่อได้ทันที

## ตั้งค่าสภาพแวดล้อมก่อนรัน Gradle (ห้ามข้าม)

```bash
export ANDROID_HOME=/home/aponith/work/android-sdk
export JAVA_TOOL_OPTIONS='-Djava.net.preferIPv4Stack=true -Duser.language=en -Duser.country=US'
```

- `ANDROID_HOME` ใน `~/.bashrc` ชี้ผิดที่ (`~/Android/Sdk` ไม่มีจริง)
- ไม่ตั้ง `user.language=en` บนเครื่อง locale ไทยจะพังที่ `mergeDebugJavaResource` ด้วย `VerifyException` (Calendar ปี พ.ศ. เกิน DOS date)
- ไม่ตั้ง IPv4 stack จะโหลด Maven Central ไม่ผ่านบนเครือข่ายนี้

## วงจร verify มาตรฐาน

งาน build หลักอยู่บน GitHub Actions (`.github/workflows/android.yml`) ทุก push ขึ้น `main` จะรัน test + lint + assemble แบบ release และอัปโหลด `atlas-debug-apk` / `atlas-release-apk` เป็น artifact ให้โหลดมาติดตั้งด้วย `gh run download <run-id> -n atlas-debug-apk -D /tmp/opencode/atlas-apk` แทนการ build ในเครื่องนี้ (เครื่องช้าและ load สูง) ใช้คำสั่ง Gradle ในเครื่องด้านล่างเฉพาะตอน offline หรือ debug งาน build เท่านั้น

```bash
./gradlew :app:testDebugUnitTest   # logic สำคัญต้องมีเทสต์ใน app/src/test/ เสมอ
./gradlew :app:lintDebug           # ต้องไม่มี error (warning เรื่องเวอร์ชันใหม่ยอมรับได้)
./gradlew :app:assembleDebug
./gradlew :app:assembleRelease     # ทุกครั้งที่แตะ provider/data/config
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n com.aistudio.atlas.agent/com.aistudio.atlas.MainActivity
```

เครื่องต้องปลดล็อก PIN ก่อนเช็กหน้าจอ/Maestro ถ้าภาพดำและ `uiautomator dump` เห็น package `com.android.systemui` แปลว่าติดหน้าจอล็อก ไม่ใช่แอปพัง ให้โน้ตว่าเช็กหน้าจอไม่ได้แล้วไปต่อ ไม่ต้องพยายามปลดล็อกแทนผู้ใช้

## แผนที่โค้ดฉบับย่อ

- `domain/model` โมเดลกลาง, `domain/repository` interface, `domain/agent` (loop + clients interface), `domain/tools` (สัญญา tool)
- `data/provider` native Anthropic/Gemini + OpenAI-compatible กลาง, `data/db` Room, `data/settings` settings.json, `data/shell` RootShell, `data/search` TinyFish/DDG/Jina, `data/device` บริการอุปกรณ์ Android
- `tools/` tool ทุกตัว ลงทะเบียนที่ `ToolFactory.builtinTools()` จุดเดียว, `presentation/` ViewModel + หน้าจอ, `di/AppContainer` ประกอบทุกอย่าง

## เพิ่ม tool ใหม่

1. เขียนคลาส `AtlasTool` ใน `tools/` (def ด้วย `Schemas` + execute คืน `ToolResult`)
2. ลงทะเบียนใน `ToolFactory.builtinTools()` ไฟล์เดียว
3. งาน IO ใช้ `Dispatchers.IO` เสมอ และแก้ path ต้องอยู่ใน workspace (`WorkspacePaths.resolve`)
4. ถ้าต้องใช้สิทธิ์ Android ให้ตรวจและคืน error บอกชื่อสิทธิ์+ทางไปอนุญาตใน Settings ห้ามสำเร็จปลอม
5. เขียน unit test ประกบ logic ที่ test ได้บน JVM (parser/คำสั่ง/ไฟล์) แล้วรันวงจร verify

Tool ที่ agent สร้างเอง (`custom_tool_create`) เก็บใน `workspace/.atlas-tools/<name>/` มี `tool.json` + สคริปต์ รับ args JSON ทาง stdin โหลดอัตโนมัติตอนเปิดแอป (ดู `tools/CustomTools.kt`)

## เชลล์ผ่าน chroot-distro (debug checklist)

เส้นทางเดียวเท่านั้น: `su -c "chroot-distro command <distro> '<คำสั่ง>'"` ไม่มี fallback ไม่ผ่าน Termux

1. เปิด Settings > Check shell (หรือเรียก tool `shell_status`) อ่านตามลำดับ: su identity -> ตำแหน่ง `chroot-distro` -> `list -i` -> คำสั่งทดสอบ `echo atlas-ok`
2. ถ้าติด Magisk prompt ให้ผู้ใช้กดอนุญาต su ให้แอป Atlas (package `com.aistudio.atlas.agent`) ก่อน แล้วกด Check shell ใหม่
3. distro เริ่มต้นคือ `arch` (ที่ติดตั้งไว้บนเครื่อง) เปลี่ยนชื่อได้ใน Settings > Linux distro
4. อ่าน log การรันล่าสุดที่ `workspace/.atlas/atlas-debug.log`

## Provider

เพิ่มเจ้าใหม่: ถ้า API พูดภาษา OpenAI-compatible ได้ ใช้ preset ชนิด OPENAI_COMPAT ใส่ base URL/key/model เอง ถ้าเป็น API เฉพาะทาง (อย่าง Anthropic Messages หรือ Gemini generateContent) เขียน client ใหม่ใน `data/provider/` ให้ implement `LlmClient` (complete + listModels) แล้วต่อใน `ProviderFactory` ทุก client ต้อง parse ผลสำเร็จและ error (HTTP status + body ตัดท้าย ไม่มี key) ให้เทสต์ parser ได้

ค้นเว็บเรียงลำดับ: TinyFish (key ใน Settings) -> whsearch ผ่าน MCP stdio (`data/mcp/McpStdioClient.kt` รันคำสั่งที่ตั้งใน Settings ข้างใน chroot-distro ต้องติดตั้ง whsearch พร้อม extra `[mcp]` ใน distro ก่อน) -> DuckDuckGo ดูอาการได้จากหมวด `mcp:` ใน atlas-debug.log

สตรีมและ reasoning: ทุก provider ใช้ `stream()` ของ `LlmClient` เท่านั้น (ไม่มี `complete()` ซ้อนอีกทาง) parser SSE อยู่ใน companion ของแต่ละ client และต้องมีเทสต์ประกบ reasoning ส่งเฉพาะเมื่อ `ReasoningSupport.supports()` เป็นจริงตามชนิด API (ดูตารางใน AGENTS) ห้ามเปิด `complete()` กลับมาโดยไม่มีเหตุผล

Markdown หน้าแชทอยู่ใน `presentation/chat/MarkdownParser.kt` (parser ล้วน ทดสอบบน JVM ได้) คู่กับ `MarkdownText.kt` (renderer) ข้อความระหว่างสตรีมที่สัญลักษณ์ยังไม่ปิดต้องพังไม่ได้

## Commit

บน `main` ตรง ๆ ข้อความ Conventional Commits ภาษาอังกฤษ แยกเฟสให้คอมไพล์และ verify ได้เป็นช่วง ๆ แล้ว push หลัง verify ผ่าน ห้าม commit `.env`/`local.properties`/keystore และห้ามแตะ `README.md` จนกว่าผู้ใช้สั่ง