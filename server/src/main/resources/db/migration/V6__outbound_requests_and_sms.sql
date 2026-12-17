CREATE TABLE public.refusal_request (
    request_id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    parcel_id varchar(32) NOT NULL REFERENCES public.parcel (parcel_id),
    requested_time timestamp(0) NOT NULL,
    request_source smallint NOT NULL,
    oper_id varchar(32) REFERENCES public.operator (oper_id),
    withdrawn_time timestamp(0),
    withdraw_oper_id varchar(32) REFERENCES public.operator (oper_id),
    CONSTRAINT ck_refusal_source CHECK (
        (request_source = 0 AND oper_id IS NULL) OR
        (request_source = 1 AND oper_id IS NOT NULL)
    ),
    CONSTRAINT ck_refusal_withdrawal CHECK (
        (withdrawn_time IS NULL AND withdraw_oper_id IS NULL) OR
        (withdrawn_time IS NOT NULL AND withdrawn_time >= requested_time)
    )
);

CREATE UNIQUE INDEX ux_refusal_active ON public.refusal_request (parcel_id)
    WHERE withdrawn_time IS NULL;

CREATE TABLE public.retention_sms (
    parcel_id varchar(32) PRIMARY KEY REFERENCES public.parcel (parcel_id),
    first_attempt_time timestamp(0) NOT NULL,
    sent_time timestamp(0),
    CONSTRAINT ck_retention_sent CHECK (
        sent_time IS NULL OR sent_time >= first_attempt_time
    )
);
