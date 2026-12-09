# 企业微信图片接口依赖

jweixin-1.2.0.js 原样取自腾讯官方 https://res.wx.qq.com/open/js/jweixin-1.2.0.js，2026-12-09取得，11,335字节，SHA256为 f71c9148687236888aea3d72b657ad58cb40076184b3acaff723df19bf8e7466。

官方企业微信“开始使用”文档仍提供该版本的兼容调用方式，并明确1.6.0暂不支持企业微信客户端。本项目保持SDK原字节，按同源静态资源提供，避免扩大script-src。仅调用chooseImage（sourceType为album、count为9）和iOS getLocalImgData；没有uploadImage或任何照片上传调用。

一手依据：https://developer.work.weixin.qq.com/document/path/90514、/90528、/90539、/100612。JS-SDK签名由本项目后端完成；ticket、access_token及Secret均不返回浏览器。
