package com.tv.overlay;

import android.accounts.AbstractAccountAuthenticator;
import android.accounts.Account;
import android.accounts.AccountAuthenticatorResponse;
import android.app.Service;
import android.content.Intent;
import android.os.Bundle;
import android.os.IBinder;

/**
 * 同步适配器的占位账号认证器：只是让 AccountManager 能创建本地账号，不涉及任何登录或网络验证。
 */
public class OverlayAccountService extends Service {

    private AbstractAccountAuthenticator authenticator;

    @Override
    public void onCreate() {
        super.onCreate();
        authenticator = new AbstractAccountAuthenticator(this) {
            @Override
            public Bundle editProperties(AccountAuthenticatorResponse response, String accountType) {
                return null;
            }

            @Override
            public Bundle addAccount(AccountAuthenticatorResponse response, String accountType,
                                     String authTokenType, String[] requiredFeatures, Bundle options) {
                return null;
            }

            @Override
            public Bundle confirmCredentials(AccountAuthenticatorResponse response, Account account,
                                             Bundle options) {
                return null;
            }

            @Override
            public Bundle getAuthToken(AccountAuthenticatorResponse response, Account account,
                                       String authTokenType, Bundle options) {
                return null;
            }

            @Override
            public String getAuthTokenLabel(String authTokenType) {
                return null;
            }

            @Override
            public Bundle updateCredentials(AccountAuthenticatorResponse response, Account account,
                                            String authTokenType, Bundle options) {
                return null;
            }

            @Override
            public Bundle hasFeatures(AccountAuthenticatorResponse response, Account account,
                                      String[] features) {
                return null;
            }
        };
    }

    @Override
    public IBinder onBind(Intent intent) {
        if (authenticator == null) onCreate();
        return authenticator.getIBinder();
    }
}