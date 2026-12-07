-- 仅对全新的本项目MySQL named volume初始化执行。
CREATE DATABASE IF NOT EXISTS nux_buildcare_test CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
GRANT ALL PRIVILEGES ON nux_buildcare_test.* TO 'buildcare'@'%';
