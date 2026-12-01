package com.simon.ledger.service;

import com.simon.ledger.dto.req.AuthLoginReq;
import com.simon.ledger.dto.req.AuthPasswordChangeReq;
import com.simon.ledger.dto.req.AuthProfileUpdateReq;
import com.simon.ledger.dto.req.AuthRegisterReq;
import com.simon.ledger.dto.resp.AuthLoginResp;
import com.simon.ledger.dto.resp.AuthUserResp;

public interface AuthService {

    AuthUserResp register(AuthRegisterReq req);

    AuthLoginResp login(AuthLoginReq req);

    void logout();

    AuthUserResp me();

    AuthUserResp updateProfile(AuthProfileUpdateReq req);

    void changePassword(AuthPasswordChangeReq req);
}
