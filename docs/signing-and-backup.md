# APK 签名与账本迁移

砚账标准版的应用 ID 是 `io.github.unlastingr.yanledger`。自托管短信测试版使用 `io.github.unlastingr.yanledger.selfhosted`，可并行安装，各自有独立的本地账本。长期原位升级需要沿用相同应用 ID、受同一证书信任的签名，以及递增的 `versionCode`。公开 CI 的预览 APK 每次以该 job 独立的临时证书构建。

本项目 CI 从已验收的 0.1.1 源码构建 `versionCode=2`，与 `versionCode=5` 的 0.1.4 标准版使用本 job 同一个临时测试证书。模拟器用 0.1.1 写入虚构账单和待确认草稿，直接覆盖安装新版，再在界面核对两条数据，同时验证 Room 从版本 1 迁移到版本 2。证书 SHA-256 指纹与 APK 文件 SHA-256 是两个不同的值，都记录在 `android-evidence/apk-signing.txt`。CI 的私钥只在 runner 临时目录内使用。

## 由自己管理后续 APK 的签名

在自己的受控电脑上，使用 Android Studio 的签名构建向导，或先构建未签名的 `:app:assembleStandardRelease` 再用 Android 构建工具 `apksigner` 签名。用 `apksigner verify --print-certs` 记下首次安装的证书指纹，后续构建签名后再次核对。将私钥单独保管并做加密备份，私钥和口令留在本机。仓库、CI Secret 和下载产物均只需要公开证据或已签名 APK。已安装的公开调试 APK 只能接受原签名可信的覆盖更新，即使新证书受用户控制也不能直接覆盖。[Android 应用签名文档](https://developer.android.com/studio/publish/app-signing)

## 账本文件

从 0.1.2 起，在「设置 → 账本文件」点「导出账本」并用 Android 文件选择器指定位置。文件是明文 JSON，含账户、已确认账单和账单备注。草稿、规则源、公钥、短信号码、接收授权和用于去重的状态保留在原安装。请选可信的本机位置并保存文件。应用只读写用户选定的文件。

在另一安装选择「导入账本」，可验证账户、金额、转账双方和真实账单条数后使用。相同编号且内容相同的记录会跳过。若编号相同但数据不同，整个导入不生效。单文件上限为 4 MiB、15000 条记录。切换签名前，先在可并行安装的构建中核对备份可完整导入。Android 自动备份和设备传输仍排除账本。

### 早期已安装预览

0.1.0 和 0.1.1 没有内建文件导出。继续保留旧预览安装可以保留账本。旧预览卸载、清除数据或更换手机不会自动把账目带到新版。

`scripts/ledger-debug-export.py` 接收一份用 Android 标准 `run-as` 复制出来的旧调试数据库。GitHub 托管模拟器分别验证了 0.1.1 源码构建和公开的 0.1.0 APK。0.1.0 的模拟账单经文件选择器导入新版，同时验证了不同签名下 Android 会拒绝覆盖安装。数据库里全是虚构数据。 [0.1.0 实包迁移证据](https://github.com/UnlastingR/yanledger/actions/runs/47289940681/artifacts/15820817671)

设备须允许调试并且原 APK 可调试；无法读取时保留原安装。下面是针对测试模拟器的复现命令，运行前先选一个本机临时目录。原始数据库可能含待确认和去重数据，应像账单一样保护。

```sh
umask 077
app=io.github.unlastingr.yanledger
adb -e shell am force-stop "$app"
adb -e exec-out run-as "$app" cat databases/yanledger.db > yanledger.db
if adb -e shell run-as "$app" test -s databases/yanledger.db-wal; then
  adb -e exec-out run-as "$app" cat databases/yanledger.db-wal > yanledger.db-wal
fi
python3 /path/to/yanledger/scripts/ledger-debug-export.py yanledger.db YanLedger-import.json
```

在新版文件选择器中导入转换后的 JSON，并核对账单。转换只导出账户和已确认账单。其他构建和实际设备的 USB 调试条件仍需分别验证。
