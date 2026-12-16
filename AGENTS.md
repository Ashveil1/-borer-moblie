# Atlas (Android) — Agent Instructions

Atlas คือ personal AI agent บนมือถือ เขียนใหม่ทั้งแอปจากศูนย์ (รื้อโค้ด Borer/security เดิมทิ้งทั้งหมด)

**กฎเหล็กข้อเดียวที่ผู้ใช้ยืนยันเป็นทางการ: ห้ามนำโค้ด Borer เดิมกลับมาใช้ ไม่ว่าจะก๊อบทั้งไฟล์หรือบางส่วน** ประวัติเก่ายังอยู่ใน git history ให้อ่านเป็นบทเรียนได้ แต่โค้ดใหม่ต้องเขียนเองตามโครงสร้างด้านล่าง

## ตัวตนแอป

- ชื่อแอป: **Atlas**
- Kotlin package: `com.aistudio.atlas`
- applicationId: `com.aistudio.atlas.agent`
- min SDK 26, compile/target SDK 36, Java 21
- ฐานข้อมูล: Room ไฟล์ `atlas.db` เวอร์ชัน 1 (เริ่มใหม่ ไม่ migrate ข้อมูลเดิม)
- โฟลเดอร์ repo และ GitHub remote (`-borer-moblie`) ยังชื่อเดิม เปลี่ยนชื่อ repo/โฟลเดอร์เมื่อผู้ใช้พร้อมทำนอก session นี้

## Stack

- Kotlin 2.2.21 (AGP 9.1.1 built-in Kotlin), Gradle wrapper `./gradlew`
- Jetpack Compose (BOM 2026.01.00) + Material 3 โทนมาตรฐาน AOSP (Material You dynamic color จากวอลเปเปอร์ระบบบน Android 12+ ใช้ baseline light/dark scheme บนรุ่นต่ำกว่า splash ตามธีมระบบทั้งสว่าง/มืด) พร้อม edge-to-edge, ไม่มี Navigation component (สลับแท็บในแอปเอง)
- Room 2.8.4, OkHttp 5.0.0-alpha.14, kotlinx-serialization 1.9.0, coroutines 1.10.2
- Voice/STT/TTS: native whisper.cpp JNI ใน `app/src/main/cpp` (pin commit กับ FetchContent, โมเดล tiny q5_1 โหลดตอน build เป็น asset), ใช้ Android system TTS (`TextToSpeech` ของเครื่อง เช่น Google TTS) เป็นเสียงหลักเมื่อติดตั้ง engine ไว้ แล้ว fallback ไป sherpa-onnx 2.0.4 AAR แบบ offline อัตโนมัติเมื่อไม่มี engine (โมเดลเสียงไทย/อังกฤษ MMS VITS ดาวน์โหลดครั้งแรกตอนใช้เข้า filesDir), org.apache.commons:commons-compress 1.27.1 สำหรับแตก tar.bz2
- Host tests: JUnit4 (pure JVM) ใน `app/src/test/java/com/aistudio/atlas/`

## คำสั่ง Build / Test (สำคัญมาก)

เครื่องนี้มีกับดักสภาพแวดล้อม 3 อย่าง ต้องตั้ง env ให้ครบทุกครั้ง ไม่งั้น build พังด้วยอาการไม่ตรงไปตรงมา:

1. `ANDROID_HOME` ใน `~/.bashrc` ชี้ไป `~/Android/Sdk` ซึ่งไม่มีจริง SDK จริงอยู่ `/home/aponith/work/android-sdk`
2. Locale ไทย (th_TH) ทำให้ Java Calendar เป็นปี พ.ศ. 2569 เกินขอบเขต DOS date (สูงสุด 2107) ของไฟล์ zip จน task `mergeDebugJavaResource` พังด้วย `VerifyException` ไม่มีข้อความ -> ต้องบังคับ `user.language=en`
3. เครือข่ายนี้ DNS คืน IPv6 เป็นหลักแต่ไม่มีเส้นทาง IPv6 -> บังคับ IPv4 stack

งาน build หลักใช้ **GitHub Actions** (`.github/workflows/android.yml` รันทุก push ขึ้น `main`: test + lint + assemble debug/release และอัปโหลด APK เป็น artifact) เครื่องนี้ช้าและไม่ต้อง build เองถ้าไม่จำเป็น โหลด APK จาก artifact ของ run ด้วย `gh run download <run-id> -n atlas-debug-apk -D /tmp/opencode/atlas-apk` แล้วติดตั้ง คำสั่งด้านล่างใช้เฉพาะตอนแก้แบบ offline หรือต้อง debug งาน build ในเครื่อง

```bash
export ANDROID_HOME=/home/aponith/work/android-sdk
export JAVA_TOOL_OPTIONS='-Djava.net.preferIPv4Stack=true -Duser.language=en -Duser.country=US'
./gradlew :app:testDebugUnitTest
./gradlew :app:lintDebug
./gradlew :app:assembleDebug
./gradlew :app:assembleRelease
```

`gradle.properties` มี `systemProp.user.language/country` และ IPv4 ไว้แล้ว แต่ Gradle worker ยังอ่าน locale จาก environment ดังนั้นคง `JAVA_TOOL_OPTIONS` ไว้ทุกคำสั่งบนเครื่องนี้

ติดตั้งและตรวจบนเครื่องจริง:

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n com.aistudio.atlas.agent/com.aistudio.atlas.MainActivity
```

- เครื่องต้อง **ปลดล็อกหน้าจอ PIN ก่อน** ไม่งั้น screencap จะดำและ Maestro รันไม่ได้ (เช็กอาการด้วย `adb shell uiautomator dump /sdcard/atlas-ui.xml` ถ้าเห็น package `com.android.systemui` และข้อความ Enter PIN คือจอล็อก ไม่ใช่แอปพัง)
- Maestro smoke flow อยู่ที่ `.maestro/flows/smoke.yaml` รันด้วย `~/.maestro/bin/maestro test .maestro/flows/smoke.yaml` หลังปลดล็อกเครื่อง

## โครงสร้างโค้ด (Clean Architecture)

```
com.aistudio.atlas
├─ MainActivity.kt                  จุดเริ่ม single-activity
├─ di/AppContainer.kt               manual DI จุดเดียวที่ประกอบทุกอย่าง
├─ domain/
│  ├─ model/Models.kt               Provider/Chat/Tool/Session/Memory/Task/Skill/Reminder
│  ├─ repository/Repositories.kt    interface ของทุก repository
│  ├─ agent/LlmClient.kt            interface provider + ProviderException
│  ├─ agent/AgentEngine.kt          agent loop ไม่จำกัดรอบ, system prompt, subagent
│  └─ tools/ToolContracts.kt        ToolContext, AtlasTool, ToolRegistry, Shell/Search/Device contract
├─ data/
│  ├─ db/                           Room entities/DAO + repository implementation (ไม่มีไฟล์เก่า)
│  ├─ settings/SettingsStore.kt     settings.json ในที่เก็บส่วนตัวของแอป
│  ├─ provider/                     native Anthropic, native Gemini, OpenAI-compatible กลาง
│  ├─ mcp/McpStdioClient.kt         MCP stdio ขั้นต่ำสำหรับ whsearch (JSON-RPC บน process ใน distro)
│  ├─ shell/RootShell.kt            su -> chroot-distro เส้นทางเดียว ไม่มี fallback
│  ├─ search/WebSearchService.kt    TinyFish -> DuckDuckGo, Jina -> direct fetch, http_request
│  └─ device/                       Calendar/Contacts/System (SMS, โทร, torch, location, photos, settings ผ่าน root)
└─ presentation/                    ViewModel (StateFlow) + Chat/History/Settings (Compose)
tools/ (นอก domain)                  implementation ของทุก tool + ToolFactory ลงทะเบียน
```

กฎงานโค้ด:

- **ไฟล์ละไม่เกิน ~400 บรรทัด** แยกตามเรื่อง ห้ามไฟล์พระเอกไฟล์เดียวยาวเป็นพัน (บทเรียนจาก BorerSessionController เดิม 2,453 บรรทัด)
- โค้ดสะอาด ไม่มี slop: ห้าม placeholder/stub ที่หลอกว่าทำงานได้ ห้าม dead code หรือฟังก์ชันว่างที่ถูกเรียกจริง ห้าม TODO ค้างงานเงียบ ๆ ถ้ายังไม่เสร็จให้ไม่ใส่เข้ามาเลย
- สไตล์หลวมเน้นใช้ได้จริง แต่จุดเสี่ยงต้องเข้ม: ห้าม `!!` กับค่าที่อาจเป็น null, งาน IO อยู่บน `Dispatchers.IO`, Compose ใช้ `collectAsStateWithLifecycle`, LazyColumn ต้องมี `key` เสมอ
- เพิ่มฟีเจอร์ใหม่เข้าตามชั้นเดิม: model -> repository interface -> data implementation -> tool/usecase -> presentation ห้ามลัดชั้นยัด logic ลงหน้าจอ
- เพิ่ม library ได้เมื่อจำเป็นและมีเหตุผล (เขียนเหตุผลไว้ใน AGENTS ถ้าเพิ่มชุดใหญ่) ห้ามเพิ่ม library ซ้ำหน้าที่กับของเดิม

## Agent และ Tool

พฤติกรรมของ agent (อยู่ใน system prompt ของ `AgentEngine` ผู้ใช้เลือกไว้ชัดเจน):

- ตอบภาษาเดียวกับผู้ใช้ (ไทย/อังกฤษ สลับตามผู้ใช้) ชื่อ tool เป็นอังกฤษเสมอ
- **งานไม่ชัดให้ถามก่อน**: ถ้าเป้าหมาย/ไฟล์/ปลายทาง/ค่ายังกำกวม ให้ถามคำถามสั้น ๆ หนึ่งข้อแล้วหยุด ห้ามเดา parameter เอง
- **ลองเองไม่จำกัดจนเสร็จ**: เมื่อ tool พัง ให้อ่าน error ปรับวิธีแล้วลองต่อ ไม่มี max turns (หยุดได้ด้วยปุ่ม Stop / ยกเลิก job)
- ไม่มีขั้นตอนถามอนุมัติกลางงาน ผู้ใช้สั่งคือจบ agent ทำได้เลย (สิทธิ์ Android/OS เช่น Magisk su และ runtime permission ยังต้องขอตามระบบ)
- ระหว่างรัน agent ใช้ foreground service (`AgentForegroundService` ชนิด special use) เพื่อให้ process และเครือข่ายอยู่รอดตอน agent สลับไปเปิดแอปอื่นหรือสั่งหน้าจอ เครื่องนี้จำกัดเครือข่ายแอปพื้นหลังไว้ชัดเจน ห้ามเริ่มรันโดยไม่สตาร์ท service นี้และต้องหยุดทุกครั้งที่จบงานไม่ว่าสำเร็จหรือล้มเหลว
- Provider ตอบแบบ stream (SSE) ทุกชนิด ข้อความไหลขึ้นหน้าจอระหว่างรอ และ markdown ระหว่างสตรีมต้องอ่านรู้เรื่องแม้สัญลักษณ์ยังไม่ปิด
- ข้อความคำตอบในหน้าแชทเรนเดอร์ markdown ครบ: หัวข้อ, ตัวหนา/เอียง/ขีดฆ่า, inline code และ code block, ลิงก์กดเปิดเบราว์เซอร์, รายการแบบจุด/ตัวเลข/เช็กลิสต์, blockquote, เส้นคั่น และตาราง (รูปใน markdown แสดงเป็นลิงก์กดได้ ยังไม่โหลดภาพฝังในตัว)

Toolset รอบแรก (ลงทะเบียนที่ `tools/ToolFactory.kt`):

- ไฟล์: `fs_list/read/write/edit/search/glob/delete/move` (อยู่ใน workspace เท่านั้น ห้ามออกนอก)
- เชลล์: `shell_exec`, `shell_status` ผ่าน `su -c "chroot-distro command <distro> ..."` โดยตรง **ไม่มี fallback ไป Android shell หรือ Termux service** ถ้าพัง error ต้องโผล่พร้อมคำสั่งที่รันและ exit code
- เว็บ: `web_search` (TinyFish ด้วย API key ของผู้ใช้ที่ใส่ใน Settings เป็นหลัก จากนั้น whsearch ผ่าน MCP stdio เมื่อตั้งคำสั่งไว้ใน Settings แล้วจึงตกไป DuckDuckGo), `web_fetch` (Jina Reader ก่อน แล้ว direct fetch), `http_request`
- ความจำ/งาน/skills: `memory_*`, `task_*`, `skill_*` (skills แบบ progressive disclosure: prompt เห็นชื่อ+คำอธิบาย โหลดเนื้อด้วย `skill_get` เมื่อใช้)
- ตัวช่วยย่อย: `delegate_task` ส่งงานให้ sub-agent บริบทแยก (sub-agent delegate ต่อไม่ได้)
- Tool สร້າງเอง: `custom_tool_create/list/delete` เก็บสคริปต์ที่ `workspace/.atlas-tools/<name>/` โหลดอัตโนมัติทุกครั้งที่เปิดแอป รับ args เป็น JSON ทาง stdin
- อุปกรณ์: `time_now`, `calendar_*`, `contacts_*`, `sms_send`, `phone_call`, `open_app`, `torch_set`, `wifi_panel`, `bluetooth_panel`, `device_settings_get/put` (ผ่าน root), `location_current`, `photos_list`, `notification_send`, `reminder_set/list/cancel`
- ควบคุมหน้าจอ (mobile screen use): `screen_screenshot` (ภาพแนบให้โมเดลเห็นในเทิร์นถัดไป บันทึกในประวัติเฉพาะข้อความแทนภาพ), `screen_ui_tree` (โครงสร้างหน้าจอพร้อมพิกัดแตะกลางเป๊ะ), `screen_tap`, `screen_double_tap`, `screen_long_press`, `screen_swipe`, `screen_type`, `screen_keyevent`, `screen_size` ทั้งหมดรันผ่าน Android root shell (`su -c` ตรง ๆ ไม่ผ่าน chroot เพราะคำสั่ง `input`/`screencap`/`uiautomator`/`wm` เป็นของ Android เอง) ส่วน `shell_exec` ฝั่ง Linux ยังคงเส้นทาง chroot เส้นทางเดียวไม่มี fallback เหมือนเดิม

การเพิ่ม tool ใหม่: เขียนคลาส `AtlasTool` (def + execute) แล้วลงทะเบียนใน `ToolFactory.builtinTools()` เท่านั้น ห้ามแก้ registry ตรงจุดอื่น ถ้า tool ต้องใช้สิทธิ์ Android ที่ยังไม่ได้รับ ให้คืน error บอกชื่อสิทธิ์และวิธีไปกดอนุญาตใน Settings ห้ามแกล้งทำสำเร็จ

ข้อจำกัดที่ตั้งใจไว้รอบ v1 (ไม่ใช่บัค): MCP มีเฉพาะ client แบบ stdio ขั้นต่ำสำหรับ whsearch ตามคำสั่งที่ตั้งใน Settings (ยังไม่มีตัวจัดการ MCP server ทั่วไปใน UI และต้องติดตั้ง whsearch รวม extra `[mcp]` ใน distro เองก่อน), ไม่มี live voice/camera/screen-share, ไม่มี checkpoint/undo และ background jobs, ไม่มีหน้าจอ Memory แยก (ดูความจำ/งานผ่านแชทและ tool)

## Provider โมเดล

เขียนใหม่ตามรูปแบบ global แบบ OpenCode/Hermes:

- Preset ใน Settings: OpenAI, Anthropic, Google Gemini, OpenRouter, Groq, Ollama (localhost) กดเพิ่ม/แก้ endpoint เองได้ทุกตัว
- ชนิด native แยกเจ้า: `AnthropicClient` (Messages API) และ `GeminiClient` (generateContent) แยกจาก `OpenAiCompatClient` ที่ใช้ร่วมทุกบริการที่พูดภาษา OpenAI-compatible ได้ (`/chat/completions` + `/models`)
- ผู้ใช้พิมพ์ base URL / API key / model เองได้ ดึงรายชื่อโมเดลด้วยปุ่ม Fetch models ในตัวแก้ไข provider
- Reasoning effort ตั้งราย provider ได้ (auto/off/low/medium/high ในตัวแก้ไข provider) และจะถูกส่งเฉพาะเมื่อ `ReasoningSupport` ยืนยันว่า provider/model นั้นรองรับตามชนิด API ของมันเท่านั้น (OpenAI `reasoning_effort`, OpenRouter `reasoning.effort`, Anthropic `thinking.budget_tokens`, Gemini `thinkingConfig`) ห้ามยิงค่าที่ไม่รองรับไปทุกรุ่น
- API key ทุกตัว (provider และ TinyFish) เก็บใน `settings.json` ที่เก็บส่วนตัวของแอปเท่านั้น **ห้าม log ห้ามฝังใน APK/BuildConfig ห้าม commit**

## Shell และ chroot-distro บนเครื่องนี้

- เครื่องมา root (Magisk) และติดตั้ง `chroot-distro` แบบ shell script ไว้แล้วที่ `/system/bin/chroot-distro` (Magisk module) ข้อมูล distro อยู่ที่ `/data/local/chroot-distro` distro ที่ติดตั้งไว้คือ `arch` (ตั้งเป็นค่าเริ่มต้นใน Settings แก้ชื่อ distro ได้)
- Atlas เรียกตรงผ่าน `su` ของแอปเอง (ผู้ใช้ต้องกดอนุญาต Magisk su ให้แอปครั้งแรก) ไม่ผ่าน Termux RunCommandService
- Debug เชลล์: ปุ่ม Check shell ใน Settings หรือ tool `shell_status` จะรายงาน identity ของ su, ตำแหน่ง binary, รายชื่อ distro ที่ติดตั้ง และผลรันคำสั่งทดสอบใน distro ตามลำดับ
- บรรทัดฐาน workspace: `Android/data/com.aistudio.atlas.agent/files/workspace` ซึ่ง bind เข้า chroot ที่ path เดียวกันผ่าน android-bind
- เครื่องมือหน้าจอใช้ `RootShell.execAndroid` (`su -c` ตรงบน Android) แยกจาก `shell_exec` ฝั่ง distro โดยตั้งใจ ไม่นับเป็น fallback ของเชลล์ Linux

## Debug

- Log การทำงานของ agent อยู่ที่ `workspace/.atlas/atlas-debug.log` (provider/model ที่ใช้แบบไม่มี key, ทุก tool call พร้อม args และ preview ผลลัพธ์, stack trace ของ error ระดับ run)
- Tool result ที่คืนให้โมเดลและแสดงบนหน้าจอต้องมีหลักฐานพอ debug ต่อได้: คำสั่งจริง, exit code, ชื่อ shell mode
- Error จาก provider ต้องมี HTTP status และเนื้อความตอบกลับตัดท้าย ห้ามแนบ header/API key
- ถ้าเปิดแอปแล้วจอดำจาก screencap ให้สงสัยจอล็อกก่อนเสมอ (ดูหัวข้อคำสั่งด้านบน)

## ความปลอดภัยและ Release

- `allowBackup=false`, cleartext อนุญาตเฉพาะกำหนดไว้ตายตัวใน `res/xml/network_security_config.xml` (localhost/127.0.0.1 สำหรับ Ollama ในเครื่อง) ที่เหลือต้อง HTTPS
- Release เปิด R8 minify + shrinkResources และมี `app/proguard-rules.pro` รองรับ kotlinx-serialization/Room ไว้แล้ว ห้ามปิด minify เพื่อหนีบัค ให้แก้ keep rules แทน (พร้อมเขียนเหตุผล)
- การเซ็น release: ถ้ามีไฟล์ `keystore.properties` ที่ root ของ repo (gitignored ดูตัวอย่างที่ `keystore.properties.example`) build จะใช้ keystore จริงจากค่านั้นทันทีและไม่ fallback ถ้าข้อมูลไม่ครบ ถ้าไม่มีไฟล์ build จะใช้ shared debug key จากไฟล์ `debug.keystore` ใน repo (public debug identity ตัวเดียวใช้ร่วมทุกเครื่องรวม CI เพื่อให้ APK ข้ามที่ลงทับอัปเดตกันได้) **ห้าม ship production ด้วย debug key** ต้องสร้าง keystore จริงและตั้ง `keystore.properties` ก่อนแจกจ่าย
- ห้าม commit `.env`, `local.properties` (อยู่ใน .gitignore แล้ว) และไฟล์ keystore ใด ๆ
- ไม่มี EngagementGate ไม่มีโหมด scan/probe และไม่มีหน้าจอ security อีกต่อไป Atlas คือ personal agent เท่านั้น

## Git และการส่งงาน

- ทำงานบน `main` ตรง ๆ ตามที่ผู้ใช้เลือก commit แยกเฟสด้วยข้อความ Conventional Commits ภาษาอังกฤษ (เช่น `feat:`, `fix:`, `chore:`, `docs:`)
- push ขึ้น remote หลัง verify ผ่านในแต่ละเฟส
- งานแต่ละเฟสต้อง verify ก่อน commit: `testDebugUnitTest` ผ่าน, `lintDebug` ไม่มี error, build อย่างน้อย debug (release เมื่อแตะ config/data/provider), ติดตั้งเครื่องจริงและเปิดแอปได้ (ถ้าเครื่องล็อกอยู่ให้บันทึกว่าเช็กหน้าจอไม่ได้แทนการแกล้งผ่าน)
- Logic สำคัญ (parser, shell command, file tools, search parser) ต้องมี unit test ใน `app/src/test/` ทุกครั้งที่เพิ่มหรือแก้
- `README.md` ของเดิมไม่ถูกแตะในรอบเขียน Atlas (คำสั่งผู้ใช้) อย่าแก้เองจนกว่าผู้ใช้บอก

## Skill ประจำโปรเจกต์

ขั้นตอนทำงานแบบกระชับสำหรับ session ถัดไปอยู่ที่ `.opencode/skills/atlas-dev/SKILL.md` (ชื่อ `atlas-dev`) ให้โหลด skill นี้ก่อนเริ่มงาน Atlas ทุกครั้งนอกเหนือจาก AGENTS ฉบับนี้