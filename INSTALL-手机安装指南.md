# 把翻译 APP 装到手机（云端编译 + 数据线安装）

本机没有 Android 编译环境，所以走「GitHub 云端编译出 APK → 下载到电脑 → 数据线装进手机」这条路。
项目已经准备好：Gradle Wrapper、云端编译脚本、Git 仓库和首次提交都已就位，你只需按下面做。

---

## 第 1 步：在 GitHub 建一个空仓库

1. 打开 https://github.com ，登录（没有账号就先注册，免费）。
2. 点右上角 **+** → **New repository**。
3. 仓库名随便填，例如 `realtime-translator`。
4. **不要**勾选 "Add a README"、"Add .gitignore"、"Add a license"——保持完全空仓库。
5. 点 **Create repository**。
6. 创建后会看到一段地址，形如：
   `https://github.com/你的用户名/realtime-translator.git`
   **复制这个地址**，下一步要用。

---

## 第 2 步：把项目传到 GitHub

在项目目录打开 Git Bash，依次执行（把 `你的仓库地址` 换成上面复制的）：

```bash
cd "C:/Users/Administrator/WorkBuddy/2026-12-15-22-29-28/RealtimeTranslator"
git remote add origin 你的仓库地址
git branch -M main
git push -u origin main
```

> 如果 push 时弹出登录窗口，用浏览器完成 GitHub 登录授权即可。
> 若提示身份验证失败，可能需要 Personal Access Token：GitHub → Settings → Developer settings →
> Personal access tokens → Tokens(classic) → Generate new token，勾选 `repo` 权限，把生成的 token 当密码用。

---

## 第 3 步：等云端编译出 APK

1. 打开你的仓库页面，点顶部 **Actions** 标签。
2. 左侧点 **Build Translator APK**，右侧会看到一次正在运行的构建（黄色圆圈）或已完成的绿色对勾。
   - 如果 push 后没自动开始：点 **Run workflow** → 选 `main` → **Run workflow** 手动触发。
3. 等 3-8 分钟（首次编译较慢）。点进这次构建，能看到进度。
4. 编译成功后，在页面最下方 **Artifacts** 处找到 **`translator-debug-apk`**，点它下载，得到一个 zip。
5. 解压 zip，里面就是 **`app-debug.apk`** —— 这就是要装到手机的安装包。

> 如果构建是红色叉号（失败）：点进去看报错日志，把红色的 error 那几行复制发给我，我来修。

---

## 第 4 步：手机准备

1. 手机打开 **设置 → 关于手机**，连点「版本号」7 次，开启开发者选项。
2. 回到 **设置 → 系统 → 开发者选项**，打开 **USB 调试**。
3. 用数据线把手机连到电脑。
4. 手机弹窗「是否允许 USB 调试」→ 点 **允许**（可勾选"一律允许"）。
5. 手机通知栏把 USB 模式设为「**传输文件(MTP)**」或「仅充电」都行，调试通道独立。

---

## 第 5 步：一条命令装到手机

在项目目录的 Git Bash 执行（把 APK 路径换成你实际解压的位置）：

```bash
# 确认手机已连接
"C:/Users/Administrator/WorkBuddy/2026-12-15-22-29-28/tools/platform-tools/adb.exe" devices
# 看到一串编号 + device 就对了

# 安装 APK
"C:/Users/Administrator/WorkBuddy/2026-12-15-22-29-28/tools/platform-tools/adb.exe" install -r "C:/路径/到/app-debug.apk"
```

看到 **Success** 就装好了。手机上会出现「Translator」或「实时翻译」图标。

> `-r` 表示覆盖安装，以后更新版本重复这一步即可。
> 若提示 `INSTALL_FAILED_VERSION_DOWNGRADE`，先把手机上旧版卸载再装：`adb uninstall com.example.translator`。

---

## 装好之后还要做两件事（否则跑不起来）

1. **填 API Key 和服务器地址**：这些写在 `AppSettings.kt` 里。改完后从第 2 步重新 push 一次，云端会重新编译出新 APK，再装一遍。
2. **启动信令服务器**：双人对话需要它在局域网中转。在你电脑上运行：
   ```bash
   cd RealtimeTranslator/server
   npm install
   npm start
   ```
   手机和电脑要连同一个 WiFi，`room.serverUrl` 已预填为这台电脑的 IP `ws://192.168.0.114:8787`。
   如果换网络导致 IP 变了，用 `ipconfig` 查新 IP 后改 `AppSettings.kt` 重新编译。

---

## 常见问题

| 现象 | 原因 / 解决 |
|---|---|
| `adb devices` 列表为空 | 手机没开 USB 调试，或弹窗没点允许；换根数据线（有的线只能充电不能传数据） |
| `error: no devices/emulators found` | 同上；或 adb 服务卡住，先 `adb kill-server` 再 `adb devices` |
| 手机安装时提示"禁止安装未知来源" | 设置里给「文件管理/浏览器」开启"安装未知应用"权限 |
| Actions 构建红色失败 | 把报错日志发我，是代码编译问题，我来修 |
| push 反复要密码 | 用 Personal Access Token，或改配 SSH key |
