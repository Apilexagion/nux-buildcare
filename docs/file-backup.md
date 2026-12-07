# 工程文件字节快照与隔离恢复

`tools/ops/file_snapshot.py`补充文件字节的本地备份/恢复能力，只处理显式指定的本项目专用暂存卷**导出目录**或NAS的`archive`子树。工具使用Python标准库及项目已有`backup_safety.py`路径/私密目录边界，不读取部署`.env`，不连接数据库、微盘或NAS管理接口，不挂载、不注册、不启停服务、不删除源或失败目录。尚未部署或对真实文件卷/NAS执行。

该工具**不能证明**在线数据库与文件的一致性、真实NAS持久性、异机可恢复、独立备份介质、RPO≤15分钟或RTO。它不实现连续binlog转存/按点恢复，也不满足或启用自动清理门槛。不得把同盘目录、成功JSON或本地临时文件测试当作上述验收证据。

## 操作边界

仅在已获准的受控一致性窗口操作：暂停本项目会改变文件/归档状态的写入后，使用匹配的数据库备份、原图/衍生图manifest及归档回执，并记录数据库恢复点与快照`manifest_sha256`。不能对共享生产卷根、个人目录、应用配置树或未核对所属项目的数据运行。工具不会自行取得业务锁或建立数据库一致性窗口；确认参数是操作者声明，不代表工具已完成在线一致性检查。

输入与输出必须是本机文件系统可见的绝对或显式相对目录路径，禁止UNC路径、`..`、符号链接及祖先重解析点。NAS须由已有受控流程挂载和核验，工具不负责证明挂载身份。备份目录必须全新，父目录必须存在；源与目标不得互为祖先。所有既有目录/文件均拒绝覆盖，失败后保留本次隔离目录供人工审查，绝不自动删除源或“修好”原数据。

保守排除`.env*`、SSH私钥名、凭证/Secret/密码名、私钥容器、SQL/dump及常见配置/脚本扩展名；扫描常见私钥头、非空密码/Secret/token字段和SQL导出特征，包括跨块及常见UTF-16/32文本。业务原图、`.blob`、`.part`及归档manifest JSON可保留。此检查可能拒绝带相似文本的业务文件，且无法识别任意编码/加密的秘密；**不能用扫描代替输入目录的人工范围审查**，没有绕过扫描选项。任何敏感项导致整次失败，不能跳过后宣称完整快照。

## 创建、校验和恢复

以下仅为参数示例，路径必须替换为本项目已核对目录；不自动创建父目录或挂载源。不要直接把真实配置/SQL备份混进文件源：

```powershell
python -X utf8 -B tools/ops/file_snapshot.py snapshot --source 'D:\BuildcareExports\files-20261208' --root-kind staging-export --destination 'E:\BuildcareBackups\files-20261208-001' --confirm-project-only --confirm-consistency-window
python -X utf8 -B tools/ops/file_snapshot.py verify --source 'E:\BuildcareBackups\files-20261208-001'
python -X utf8 -B tools/ops/file_snapshot.py restore --source 'E:\BuildcareBackups\files-20261208-001' --destination 'D:\BuildcareRecovery\files-20261208-001' --confirm-project-only --confirm-consistency-window
```

对已核对的NAS`archive`子树使用`--root-kind nas-archive`。该字段仅记录输入类别，不验证真实NAS身份，也不升级归档数据库回执。

快照`data/`保存原相对路径、原字节和空目录；`manifest.json`记录固定格式、项目、类别、UTC创建时间及每个文件的大小/SHA256，不保存源绝对路径或凭证。`COMPLETE.json`最后写入并绑定manifest摘要。读取前、打开后、读取后及整次结束均复核文件/目录身份、元数据、清单和内容；不能稳定读取或出现新增/删除/变更即失败。按固定块流式读写，不把原图整批载入内存；目录清单上限100,000项，元数据上限32MiB。

恢复首先独立校验完整清单、完成标记和所有文件字节，通过后才创建全新隔离目录，再次核对复制过程与结束时的源。恢复字节位于目标`data/`，最后生成`RESTORE-COMPLETE.json`；仅有该标记且命令成功才表示本次隔离恢复的字节核验通过。它不会覆盖运行卷或改业务数据库。标记/摘要不提供数字签名，应另存到受控证据记录；可同时篡改内容及所有清单的攻击者不在摘要完整性保证内。

Windows新输出根沿用项目备份工具的当前用户/SYSTEM受保护ACL，子目录继承；非Windows使用私密目录/文件模式。拒绝硬链接、特殊文件、路径穿越、大小写路径别名、设备名和目录链接，不追随链接取数。读写均反复核对身份，但标准库工具不提供跨平台原子目录事务，必须保持窗口内源稳定并防止同权限恶意并发替换；出现I/O异常只输出固定失败码，不输出原始异常、文件内容或敏感文件名。

## 本地验证

```powershell
python -X utf8 -B -m unittest discover -s tools/ops -p test_file_snapshot.py -v
```

2026-12-08本机执行上述命令，最终31项全部通过（49.504秒）。测试仅使用新建临时文件和目录，覆盖多块业务原图/manifest、空目录、完整恢复、字节篡改、源读取/复制后漂移、清单穿越、真实硬链接、Windows真实NTFS目录链接、跨块长空白凭证字段、排他目标和脱敏CLI。特殊文件在POSIX使用真实FIFO，在Windows以属性夹具验证拒绝分支。测试不访问生产卷、真实NAS或部署配置，不代表独立介质或异机演练已通过。
