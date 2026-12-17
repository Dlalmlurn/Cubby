CREATE TABLE public.verification_code (
    mobile varchar(11) NOT NULL,
    purpose varchar(16) NOT NULL,
    code_hash text NOT NULL,
    original_user_id varchar(32) REFERENCES public.user_account(user_id),
    sent_time timestamp(0) NOT NULL,
    expire_time timestamp(0) NOT NULL,
    consumed_time timestamp(0),
    CONSTRAINT pk_verification_code PRIMARY KEY (mobile, purpose),
    CONSTRAINT ck_verification_mobile CHECK (mobile ~ '^1[3-9][0-9]{9}$'),
    CONSTRAINT ck_verification_purpose CHECK (purpose IN ('REGISTER', 'LOGIN', 'REBIND')),
    CONSTRAINT ck_verification_subject CHECK ((purpose = 'REBIND') = (original_user_id IS NOT NULL)),
    CONSTRAINT ck_verification_hash CHECK (btrim(code_hash) <> ''),
    CONSTRAINT ck_verification_lifetime CHECK (expire_time > sent_time),
    CONSTRAINT ck_verification_consumed CHECK (
        consumed_time IS NULL OR (consumed_time >= sent_time AND consumed_time < expire_time)
    )
);

CREATE TABLE public.operator_credential (
    oper_id varchar(32) NOT NULL REFERENCES public.operator(oper_id),
    password_hash text NOT NULL,
    disabled_time timestamp(0),
    CONSTRAINT pk_operator_credential PRIMARY KEY (oper_id),
    CONSTRAINT ck_operator_password_hash CHECK (btrim(password_hash) <> '')
);

CREATE TABLE public.device_credential (
    device_id varchar(64) NOT NULL,
    secret_hash text NOT NULL,
    disabled_time timestamp(0),
    CONSTRAINT pk_device_credential PRIMARY KEY (device_id),
    CONSTRAINT ck_device_id CHECK (device_id <> '' AND device_id = btrim(device_id)),
    CONSTRAINT ck_device_secret_hash CHECK (btrim(secret_hash) <> '')
);

CREATE TABLE public.auth_session (
    session_id uuid NOT NULL DEFAULT gen_random_uuid(),
    subject_type varchar(16) NOT NULL,
    user_id varchar(32) REFERENCES public.user_account(user_id),
    oper_id varchar(32) REFERENCES public.operator_credential(oper_id),
    device_id varchar(64) REFERENCES public.device_credential(device_id),
    workstation_id varchar(64),
    issued_time timestamp(0) NOT NULL,
    expire_time timestamp(0) NOT NULL,
    revoked_time timestamp(0),
    CONSTRAINT pk_auth_session PRIMARY KEY (session_id),
    CONSTRAINT ck_auth_session_subject CHECK (
        num_nonnulls(user_id, oper_id, device_id) = 1 AND (
            (subject_type = 'USER' AND user_id IS NOT NULL)
            OR (subject_type = 'OPERATOR' AND oper_id IS NOT NULL)
            OR (subject_type = 'DEVICE' AND device_id IS NOT NULL)
        )
    ),
    CONSTRAINT ck_auth_session_workstation CHECK (
        (subject_type = 'OPERATOR' AND workstation_id IS NOT NULL
            AND btrim(workstation_id) <> '' AND workstation_id = btrim(workstation_id))
        OR (subject_type <> 'OPERATOR' AND workstation_id IS NULL)
    ),
    CONSTRAINT ck_auth_session_lifetime CHECK (expire_time > issued_time),
    CONSTRAINT ck_auth_session_revoked CHECK (revoked_time IS NULL OR revoked_time >= issued_time)
);
CREATE UNIQUE INDEX ux_auth_session_workstation
    ON public.auth_session (workstation_id)
    WHERE workstation_id IS NOT NULL AND revoked_time IS NULL;
CREATE INDEX ix_auth_session_device
    ON public.auth_session (device_id)
    WHERE device_id IS NOT NULL AND revoked_time IS NULL;

ALTER TABLE public.verification_code
    ADD COLUMN failed_attempts smallint NOT NULL DEFAULT 0,
    ADD CONSTRAINT ck_verification_attempts CHECK (failed_attempts BETWEEN 0 AND 5),
    ADD CONSTRAINT ck_verification_usable CHECK (consumed_time IS NULL OR failed_attempts < 5);

INSERT INTO public.operator (oper_id, oper_name) VALUES ('OP01', '值班员')
    ON CONFLICT (oper_id) DO NOTHING;
