package cn.meijia.buildcare;

/** Prepared只持有短时服务端token闭包；不暴露到日志、API、Outbox或业务事务。 */
interface NotificationGateway {
    record Delivery(String externalUserId,String summary,String path) {
        @Override public String toString(){return "NotificationDelivery[redacted]";}
    }
    enum Kind { SENT, RATE_LIMITED, FAILED, UNKNOWN }
    record Outcome(Kind kind,String code,String messageId) {
        static Outcome sent(String id){return new Outcome(Kind.SENT,null,id);}
        static Outcome failed(String code){return new Outcome(Kind.FAILED,code,null);}
        static Outcome unknown(String code){return new Outcome(Kind.UNKNOWN,code,null);}
        static Outcome limited(){return new Outcome(Kind.RATE_LIMITED,"PLATFORM_RATE_LIMITED",null);}
    }
    @FunctionalInterface interface Prepared { Outcome send(Delivery delivery); }
    Prepared prepare();
    final class PreparationFailure extends RuntimeException {
        PreparationFailure(){super("NOTIFICATION_TOKEN_UNAVAILABLE",null,false,false);}
    }
}
