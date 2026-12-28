package com.frostwire.icebase;

import java.io.IOException;

final class Disconnect {
    static boolean matches(Throwable failure) {
        try {
            for (int i=0; failure != null && i<16; i++, failure=failure.getCause()) {
                switch (failure.getClass().getName()) {
                    case "org.apache.catalina.connector.ClientAbortException":
                    case "org.eclipse.jetty.io.EofException":
                    case "org.springframework.web.context.request.async.AsyncRequestNotUsableException":
                        return true;
                }
                if (!(failure instanceof IOException)) continue;
                String message = failure.getMessage();
                if (message == null) continue;
                for (int j=0; j<Math.min(message.length(),512); j++)
                    if (message.regionMatches(true,j,"broken pipe",0,11)
                        || message.regionMatches(true,j,"connection reset",0,16)) return true;
            }
        } catch (Throwable ignored) {}
        return false;
    }
}
