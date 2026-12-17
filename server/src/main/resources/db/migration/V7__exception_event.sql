CREATE TABLE public.exception_event (
    event_id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    parcel_id varchar(32) NOT NULL REFERENCES public.parcel(parcel_id),
    event_time timestamp(0) NOT NULL,
    source text NOT NULL CHECK (source IN ('USER','STAFF','CHECK')),
    action text NOT NULL CHECK (action IN ('REPORT','CLASSIFY','INVESTIGATE','REOPEN','UPHOLD','CLOSE')),
    user_id varchar(32) REFERENCES public.user_account(user_id),
    oper_id varchar(32) REFERENCES public.operator(oper_id),
    last_event_id bigint,
    previous_type smallint CHECK (previous_type IN (0,1,2,3)),
    exception_type smallint NOT NULL CHECK (exception_type IN (0,1,2,3,4)),
    text text NOT NULL CHECK (btrim(text) <> ''),
    evidence_refs text[] NOT NULL DEFAULT '{}',
    pending text NOT NULL CHECK (pending IN ('NONE','CLASSIFY','REVIEW')),
    handling text CHECK (handling IN ('ONLY','SUPPLEMENT','LOST','RETURN')),
    responsible_party text,
    CONSTRAINT uq_exception_parcel_event UNIQUE (parcel_id, event_id),
    CONSTRAINT fk_exception_previous FOREIGN KEY (parcel_id, last_event_id)
        REFERENCES public.exception_event(parcel_id, event_id),
    CONSTRAINT ck_exception_previous CHECK (last_event_id IS NULL OR last_event_id < event_id),
    CONSTRAINT ck_exception_actor CHECK (
        num_nonnulls(user_id, oper_id) = 1 AND (source = 'USER') = (user_id IS NOT NULL)
    ),
    CONSTRAINT ck_exception_origin CHECK (
        (source = 'STAFF' OR action = 'REPORT')
        AND (source <> 'USER' OR exception_type <> 3)
        AND (source <> 'CHECK' OR exception_type = 3)
    ),
    CONSTRAINT ck_exception_material CHECK (
        (action = 'REPORT' AND char_length(text) <= 200)
        OR (action <> 'REPORT' AND exception_type <> 4 AND pending = 'NONE')
    ),
    CONSTRAINT ck_exception_result CHECK (
        (action = 'CLOSE') = (handling IS NOT NULL)
        AND (responsible_party IS NULL OR action = 'CLOSE')
    )
);
CREATE INDEX ix_exception_user ON public.exception_event (user_id, event_time DESC, event_id DESC)
    WHERE user_id IS NOT NULL;
CREATE UNIQUE INDEX ux_exception_loss ON public.exception_event (parcel_id)
    WHERE handling = 'LOST';
