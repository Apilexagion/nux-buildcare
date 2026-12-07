# 独立单仓库与P0资源隔离

采用Vue H5、Java API、MySQL的单仓库，并为P0新建独立Compose项目、网络和named volumes。现有主机已承载多个业务，复用数据库和重启Docker会扩大影响，因此P0只监听localhost新端口，不改现有网关或容器。生产拓扑继续按计划书的EasyTier/ECS/NAS设计，但须真实验证后才能实施。
