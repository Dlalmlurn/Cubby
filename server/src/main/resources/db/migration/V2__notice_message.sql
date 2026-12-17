CREATE TABLE public.notice_message (
    message_id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    event_key text NOT NULL UNIQUE,
    recipient_id varchar(32) NOT NULL REFERENCES public.user_account (user_id),
    parcel_id varchar(32) REFERENCES public.parcel (parcel_id),
    order_id varchar(32) REFERENCES public.send_order (order_id),
    title varchar(100) NOT NULL,
    content text NOT NULL,
    created_time timestamp(0) NOT NULL DEFAULT LOCALTIMESTAMP(0),
    read_time timestamp(0) NULL,
    CONSTRAINT ck_notice_message_source CHECK (num_nonnulls(parcel_id, order_id) <= 1),
    CONSTRAINT ck_notice_message_read CHECK (read_time IS NULL OR read_time >= created_time)
);

CREATE INDEX ix_notice_recipient
    ON public.notice_message (recipient_id, created_time DESC, message_id DESC);
