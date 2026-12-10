# PhonePad – Biến điện thoại thành tay cầm chơi game cho máy tính

[English](README.en.md)

Cài app PhonePad lên điện thoại Android, mở **PhonePad.exe** trên máy tính Windows: điện thoại thành
tay cầm / bàn phím ảo qua Wi‑Fi hoặc Bluetooth, độ trễ thấp, và có thể xem luôn hình máy tính trên điện thoại.

## Tải về

Vào trang **[Releases](https://github.com/cowphuc123/PhonePad/releases/latest)**, có 2 phần:

| File | Dùng cho |
|---|---|
| `PhonePad-PC-v….exe` | **Máy tính Windows 10/11** – một file, không cần cài Python. |
| `PhonePad-Android-v….apk` | **Điện thoại Android 8+** – mở file trên điện thoại để cài (cho phép *cài ứng dụng không rõ nguồn*). |

## Chạy

1. Máy tính: mở **`PhonePad-PC-v….exe`**. Cửa sổ PhonePad hiện IP của máy và các điện thoại đang kết nối.
   Lần đầu Windows hỏi tường lửa → chọn **Cho phép** ở *Mạng riêng tư (Private)*.
   (Windows SmartScreen có thể cảnh báo vì exe chưa ký số: bấm *More info → Run anyway*.)
2. Điện thoại (cùng Wi‑Fi): mở app **PhonePad** → app tự tìm máy tính. Không thấy thì nhập IP hiện trên cửa sổ PhonePad.
3. **Lần đầu** với mỗi điện thoại: app hỏi **mã PIN 6 số** – nhập mã đang hiện ở mục *Ghép điện thoại* trên cửa sổ
   PhonePad. Từ lần sau điện thoại tự kết nối, không hỏi lại.
4. Đóng cửa sổ PhonePad (hoặc bấm **Tắt PhonePad**) là tắt hẳn.

Máy tính **chỉ nhận điện thoại đã ghép bằng mã PIN**; xem mục [An toàn & bảo mật](#an-toàn--bảo-mật).

## Wi‑Fi hay Bluetooth?

Từ bản **0.8** màn hình đầu của app có hai nút cho mỗi máy tính, dưới mỗi nút là **số đo trực tiếp**: độ trễ (ms, càng
nhỏ càng tốt) và tốc độ (Mbps, càng lớn hình càng nét). Dấu ⭐ là đường nên chọn. App nhớ lựa chọn cho lần sau; muốn đổi
thì bấm **nút thoát** (bên phải thanh trên cùng) trong màn hình chơi.

- **Dùng Bluetooth lần đầu:** bật Bluetooth trên máy tính → ghép điện thoại với máy tính trong *Cài đặt Bluetooth* → trong
  app chạm nút **🔵 Bluetooth**, cho phép quyền *Thiết bị ở gần*. Cửa sổ PhonePad ghi *Bluetooth: sẵn sàng* là được.
- Vẫn phải ghép mã PIN và ký mọi gói như qua Wi‑Fi. Không cần chung mạng Wi‑Fi.
- Bluetooth chỉ khoảng 1–2 Mbps: nút bấm chạy tốt, còn hình máy tính nhỏ và mờ hơn (360p–480p, 24 khung/giây), tự hạ thêm
  khi đường truyền không kịp. Muốn hình nét thì dùng Wi‑Fi.

## Cập nhật

Cả hai bản tự kiểm tra trang Releases trên GitHub (từ bản 0.3):
- **Máy tính:** có bản mới thì cửa sổ PhonePad hiện nút **⬆ Cập nhật lên v…** (góc dưới). Bấm → tải exe mới,
  kiểm tra mã SHA‑256, tự thay file exe đang dùng và mở lại. Bố cục, ffmpeg giữ nguyên.
- **Điện thoại:** màn hình đầu của app hiện nút **⬆ Cập nhật lên bản …**. Bấm → tải APK, Android hỏi xác nhận cài.
  Lần đầu Android yêu cầu bật *Cho phép từ nguồn này* cho PhonePad.
- Nên cập nhật cả hai cùng lúc (máy tính và app cùng số phiên bản). Từ **0.7** bắt buộc: máy tính 0.7 chỉ nhận
  app 0.7 trở lên (app cũ sẽ báo cần cập nhật), sau đó ghép bằng mã PIN một lần.
- Bản 0.2 trở về trước chưa có nút này: tải tay bản mới ở trang Releases một lần.

## Hai kiểu điều khiển

| Hồ sơ mẫu | Máy tính nhận được |
|---|---|
| **Tay cầm Xbox** | Tay cầm Xbox 360 ảo (game nhận như tay cầm thật, có cần analog). Cần driver ViGEmBus, xem bên dưới. |
| **Bàn phím WASD** | Phím bàn phím và chuột thật (chạy với mọi game, không cần cài thêm). |

### Tự tạo bố cục
Trong app bấm **✎ Sửa**:
- **+ Nút** – nút tròn / vuông / chữ nhật, gán **bất kỳ phím nào** (chữ, số, F1–F12, Shift, Space, chuột trái/phải, nút Xbox…). Chọn kiểu *Giữ* hoặc *Bật/tắt*.
- **+ Joystick** – cần di chuyển: 4 hướng gán 4 phím tuỳ ý (W A S D, T F G H, mũi tên…), kéo chéo sẽ bấm 2 phím cùng lúc. Hoặc chọn chế độ *cần analog trái/phải* của tay cầm Xbox.
- **+ D‑pad** – thập tự 4 hướng, gán phím tuỳ ý.
- Kéo để di chuyển, thanh trượt để đổi kích thước.
- **Hồ sơ:** trình sửa mở đúng hồ sơ bạn đang chơi. Chạm **tên hồ sơ ▾** (góc trái thanh trên) để mở danh sách
  hồ sơ: chạm một hồ sơ để sửa nó, đổi tên, chọn vùng hình máy tính, **↑ ↓** sắp xếp, **⧉** sao chép, **🗑** xoá;
  thêm hồ sơ *Trống / Mẫu Xbox / Mẫu bàn phím*.
- **Tự lưu:** mọi thay đổi tự lưu lên máy tính sau nửa giây – thanh trên ghi *✓ Đã lưu / ⟳ Đang lưu… / ⚠ Chưa lưu được*
  (mất kết nối thì tự thử lại; bấm **✓ Xong** lúc chưa lưu được sẽ được hỏi trước khi thoát).
- **↶ Hoàn tác** từng bước (kể cả lỡ xoá nút hay xoá cả hồ sơ).
- **✓ Xong** quay lại chơi bằng hồ sơ vừa sửa.
- **Chia sẻ / sao lưu:** *Lấy mã hồ sơ này* cho ra một đoạn mã để chép (gửi bạn bè, cất đi); *Dán mã hồ sơ* để thêm lại.

Bố cục lưu trên máy tính (`%LOCALAPPDATA%\PhonePad\layouts.json`, nút **Mở thư mục dữ liệu** trên cửa sổ),
nên điện thoại nào kết nối cũng dùng được. Nhiều điện thoại sửa cùng lúc thì mỗi máy chỉ ghi đè hồ sơ nó sửa,
không làm mất hồ sơ của máy khác. Mỗi lần lưu, bản trước được cất vào thư mục `backups` (giữ 10 bản gần nhất):
lỡ tay thì chép một bản trong đó đè lên `layouts.json` khi PhonePad đang tắt.

## Tay cầm Xbox ảo

Cần driver **ViGEmBus**. Nếu cửa sổ PhonePad báo *chưa có driver ViGEmBus*, bấm **Cài driver**
(bộ cài đi kèm exe, Windows sẽ hỏi quyền Administrator), cài xong tắt và mở lại PhonePad.

## Chơi 4 người

- Mỗi điện thoại (hồ sơ **Tay cầm Xbox**) = 1 tay cầm Xbox ảo riêng. Windows cho tối đa **4 tay cầm Xbox**
  (kể cả tay cầm thật đang cắm), nên chơi được tới 4 điện thoại; ai bấm nút trước thì thành tay cầm trước.
- Thanh trên app hiện **🎮1…🎮4** = bạn là tay cầm / người chơi số mấy (game dùng đúng số này).
  Cửa sổ PhonePad cũng ghi *tay cầm N* cạnh IP từng điện thoại.
- Cả 4 điện thoại bật **📺** cùng lúc được. Mỗi điện thoại một hình khác nhau:
  - **Game chia 4 màn hình:** trong **✎ Sửa → ⚙ Hồ sơ → Hình máy tính** chọn *1/4 góc trên trái / trên phải /
    dưới trái / dưới phải* (mỗi người một hồ sơ, hoặc mỗi điện thoại chọn hồ sơ của mình).
  - **Nucleus Co-op (mỗi người một cửa sổ game):** trên cửa sổ PhonePad, ô cạnh mỗi điện thoại chọn cửa sổ
    game của người đó. Để *Như ô Phát lên điện thoại* thì điện thoại đó xem nguồn chung bên dưới.
    Bấm – trên các cửa sổ đó cũng được giấu đi mà vẫn chạy như bình thường.
- Các điện thoại xem cùng một hình thì dùng chung một luồng (máy tính chỉ nén một lần); tối đa 4 hình khác
  nhau cùng lúc. Mỗi hình ~10 Mbps (720p) / 18 Mbps (1080p) trên Wi‑Fi: 4 người nên dùng Wi‑Fi 5 GHz và 720p.

## Xem hình máy tính trên điện thoại

Trong app bấm **📺** để bật/tắt **hình máy tính** làm nền phía sau các nút (người chơi 2 không cần nhìn màn hình máy tính).
- Lần đầu: trên cửa sổ PhonePad bấm **Tải ffmpeg** (chỉ một lần).
- **Chỉ phát một app:** ở ô **Phát lên điện thoại** trên cửa sổ PhonePad chọn cửa sổ của app/game thay vì *Toàn màn hình*.
  Điện thoại chỉ thấy đúng cửa sổ đó, kể cả khi nó bị cửa sổ khác che hay bạn đang dùng app khác (Alt+Tab).
  Bấm **–** (thu nhỏ) trên cửa sổ đó thì PhonePad *giấu* nó thay vì để thu nhỏ thật (ô *Bấm – trên cửa sổ đó thì
  giấu đi nhưng vẫn chạy cho điện thoại*, bật sẵn): bạn không thấy cửa sổ nữa, nhưng game vẫn chạy, điện thoại vẫn
  thấy hình và điều khiển được bằng hồ sơ **Tay cầm Xbox** (phím bàn phím từ điện thoại luôn vào cửa sổ đang
  được chọn trên máy tính nên không điều khiển được cửa sổ đang giấu). Bấm nút của nó trên thanh tác vụ hoặc
  Alt+Tab tới nó là hiện lại. Tắt ô đó thì cửa sổ thu nhỏ thật: Windows ngừng vẽ nó, điện thoại giữ hình cuối.
  Game tự tạm dừng khi không được chọn (một số game Unity) thì vẫn dừng, cần bật tuỳ chọn chạy nền của game.
  Game tắt rồi mở lại vẫn tự nhận ra (theo tên chương trình); lựa chọn được nhớ cho lần sau.
  Chế độ này cần bản ffmpeg khác (nút **Tải ffmpeg** hiện lại, ~115 MB) và chạy tốt nhất với game ở chế độ
  cửa sổ / không viền (*windowed / borderless*), vì game toàn màn hình thật thường tự thu nhỏ khi Alt+Tab.
  Card NVIDIA cần driver 610 trở lên để nén bằng NVENC; driver cũ hơn thì tự dùng Intel Quick Sync.
- Máy tính chụp màn hình và nén bằng card NVIDIA (NVENC), không có thì Intel Quick Sync; gửi UDP; điện thoại giải mã phần cứng.
  Đo trên máy thử: nén ~23 ms, 60 fps. Thanh trên app hiện fps và độ trễ hình ước tính.
- Game chia đôi màn hình: trong **✎ Sửa → ⚙ Hồ sơ → Hình máy tính** chọn *Nửa trái/phải/trên/dưới*
  cho từng hồ sơ. Chất lượng 720p/1080p chọn trong menu tên hồ sơ.
- Mất gói Wi‑Fi thì hình có thể nhoè thoáng qua, tự lành trong tối đa 2 giây.

## Để độ trễ thấp nhất

App gửi trạng thái nút qua **UDP** ngay khi chạm (mất gói không làm kẹt phím vì gói sau mang đủ trạng thái),
bật chế độ **Wi‑Fi độ trễ thấp** của Android. Thời gian xử lý trên máy tính ≈ 0,1 ms; độ trễ thực tế gần như chỉ còn là của mạng.

Mẹo thêm:
- Dùng **Wi‑Fi 5 GHz**, máy tính cắm dây LAN vào router → thường 3–10 ms.
- **Chia sẻ mạng qua USB (USB tethering)**: cắm cáp, bật *Chia sẻ Internet qua USB* trên điện thoại → thường 1–2 ms và ổn định nhất.

## An toàn & bảo mật

PhonePad cho điện thoại bấm phím và xem màn hình máy tính, nên mặc định chặn mọi người lạ:

- **Ghép bằng mã PIN:** điện thoại phải nhập mã PIN 6 số ngẫu nhiên hiện trên cửa sổ PhonePad (chỉ lần đầu).
  Mã dùng một lần, đổi sau mỗi lần ghép. Khi đã có điện thoại ghép, mã chỉ hiện khi bạn bấm **Ghép điện thoại mới**
  (mở 5 phút) – lúc khác không ai ghép thêm được.
- **Chống dò mã:** sai 3 lần → đổi mã mới; một máy sai 5 lần → chặn máy đó 10 phút; sai 10 lần trong 10 phút →
  tự đóng chế độ ghép. Mọi lần sai đều ghi vào nhật ký trên cửa sổ PhonePad.
- **Không nghe lén được mã:** lúc ghép, hai bên trao khoá kiểu ECDH (P‑256), mã PIN không đi qua mạng; khoá dùng về
  sau cũng không bao giờ gửi qua mạng.
- **Mọi gói đều có chữ ký:** nút bấm, xin hình, sửa bố cục đều ký bằng khoá riêng của phiên (HMAC‑SHA256) và có số
  thứ tự – gói giả, gói bị sửa hay gói chép lại để gửi lại đều bị bỏ. Hình máy tính chỉ gửi cho điện thoại đã ghép.
- **Quản lý điện thoại:** cửa sổ PhonePad → **Quản lý…** xem các điện thoại đã ghép (tên máy, lần dùng cuối), **Gỡ**
  máy bị mất / không dùng nữa (bị ngắt ngay, phải nhập PIN mới vào lại được).
- **Chặn phím Windows (⊞)** từ điện thoại (Win+R rồi gõ lệnh là chạy được mọi thứ). Cần thì bật trong **Quản lý…**.
- Khoá ghép lưu trên máy tính được mã hoá bằng DPAPI của Windows (chỉ tài khoản Windows của bạn đọc được);
  trên điện thoại nằm trong vùng riêng của app.
- Tự cập nhật chỉ tải từ trang Releases của dự án qua HTTPS và kiểm tra mã SHA‑256 trước khi thay file.

Nên làm thêm:
- Khi Windows hỏi tường lửa, chỉ cho phép **Mạng riêng tư (Private)**; không bật PhonePad trên Wi‑Fi công cộng
  (quán cà phê, trường học…). Tắt PhonePad khi không chơi.
- Ghép điện thoại ở mạng nhà mình. (Giới hạn còn lại: kẻ chiếm quyền điều hướng mạng *đúng lúc đang ghép* có thể
  dò được mã; sau khi ghép xong thì không còn rủi ro này.)
- Hình máy tính gửi qua Wi‑Fi **không mã hoá** (để độ trễ thấp): người cùng mạng bắt gói có thể xem được hình,
  nhưng không điều khiển được. Đừng phát lên điện thoại khi trên màn hình có thông tin nhạy cảm.
- Chỉ chạy PhonePad bằng quyền Administrator khi game cần.

## Ngôn ngữ

Từ bản **0.9** PhonePad có 12 ngôn ngữ. App theo ngôn ngữ điện thoại, cửa sổ trên máy tính theo ngôn ngữ Windows
(ai đang dùng bản cũ thì vẫn là tiếng Việt); đổi ở nút **🌐** trong app và ô **🌐 Ngôn ngữ** trên cửa sổ PhonePad.
Các bản dịch nằm trong `lang/`, do máy dịch; sửa xong chạy `python tools/gen_lang.py`.

## Lưu ý
- Nếu game chạy bằng quyền **Administrator**, hãy chạy PhonePad bằng quyền Administrator (chuột phải → *Run as administrator*) thì phím mới vào game.
- Đổi cổng: `PhonePad.exe --port 9000 --udp-port 9001`.

## Chạy từ mã nguồn / tự build

```
pip install aiohttp vgamepad psutil customtkinter
python server.py              # cửa sổ PhonePad; --console để chỉ in ra console
```
`start.bat` làm việc tương tự. Khi chạy từ mã nguồn, bố cục và ffmpeg nằm ngay trong thư mục dự án.

Build lại cả exe và APK (cần `pip install pyinstaller pillow` và Android SDK):
```
powershell -ExecutionPolicy Bypass -File tools\make_release.ps1
```
Kết quả nằm trong `dist\`. Chỉ build APK: `cd android && gradlew.bat assembleGithubDebug`.
Bản CH Play (`.aab`, không tự cập nhật): thêm `-Play` – xem [tools/PLAY_RELEASE.md](tools/PLAY_RELEASE.md).
Chính sách quyền riêng tư: [PRIVACY.md](PRIVACY.md).
