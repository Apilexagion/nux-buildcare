# Java17使用受维护的Spring Boot4.1分支

计划书建议受维护的Boot3.x，但2026-12-07核验Spring官方支持表显示3.5的OSS维护已于2026-06结束。新工程采用Java17及Boot4.1.3（OSS维护至2027-07），保持Java17而避免从已结束社区维护的分支开始；比最新4.2.0选择已有补丁迭代的4.1。暂不使用依赖旧Boot3的企业脚手架，接口保持HTTP/SQL边界。

来源： https://spring.io/projects/spring-boot ，其官方支持表构建数据 https://spring.io/page-data/projects/spring-boot/page-data.json ；Java兼容要求 https://docs.spring.io/spring-boot/4.1/system-requirements.html 。影响：需按Boot4依赖与测试模块核验，不能照抄Boot3示例。到2027-07前安排升级评估。
