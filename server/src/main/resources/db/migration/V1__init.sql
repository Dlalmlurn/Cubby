-- PostgreSQL; UTF8 database; public schema.

CREATE TABLE public.user_account (
    user_id varchar(32) NOT NULL DEFAULT (replace(gen_random_uuid()::text, '-', '')),
    user_name varchar(50) NULL,
    mobile varchar(11) NOT NULL,
    CONSTRAINT pk_user_account PRIMARY KEY (user_id),
    CONSTRAINT ck_user_account_user_name CHECK (user_name IS NULL OR char_length(btrim(user_name)) > 0),
    CONSTRAINT ck_user_account_mobile CHECK (mobile ~ '^1[3-9][0-9]{9}$')
);
CREATE UNIQUE INDEX ux_user_mobile
    ON public.user_account (mobile);

CREATE TABLE public.operator (
    oper_id varchar(32) NOT NULL,
    oper_name varchar(50) NOT NULL,
    CONSTRAINT pk_operator PRIMARY KEY (oper_id),
    CONSTRAINT ck_operator_oper_name CHECK (char_length(btrim(oper_name)) > 0)
);

CREATE TABLE public.shelf_location (
    shelf_no varchar(20) NOT NULL,
    layer_no smallint NOT NULL,
    stored_count integer NOT NULL DEFAULT (0),
    CONSTRAINT pk_shelf_location PRIMARY KEY (shelf_no, layer_no),
    CONSTRAINT ck_shelf_location_shelf_no CHECK (char_length(shelf_no) > 0 AND shelf_no = btrim(shelf_no) AND position('-' in shelf_no) = 0),
    CONSTRAINT ck_shelf_location_layer_no CHECK (layer_no > 0),
    CONSTRAINT ck_shelf_location_stored_count CHECK (stored_count >= 0)
);

CREATE TABLE public.tariff_standard (
    tariff_id integer GENERATED ALWAYS AS IDENTITY NOT NULL,
    carrier_name varchar(60) NOT NULL,
    apply_condition varchar(500) NOT NULL,
    billing_rule varchar(1000) NOT NULL,
    is_enabled boolean NOT NULL DEFAULT (TRUE),
    CONSTRAINT pk_tariff_standard PRIMARY KEY (tariff_id)
);
CREATE INDEX ix_tariff_carrier
    ON public.tariff_standard (carrier_name, is_enabled);

CREATE TABLE public.parcel (
    parcel_id varchar(32) NOT NULL DEFAULT (replace(gen_random_uuid()::text, '-', '')),
    carrier_name varchar(60) NOT NULL,
    waybill_no varchar(64) NOT NULL,
    recipient_mobile varchar(11) NOT NULL,
    recipient_id varchar(32) NULL,
    shelf_no varchar(20) NOT NULL,
    layer_no smallint NOT NULL,
    packaging_status smallint NOT NULL,
    inbound_time timestamp(0) NOT NULL DEFAULT (clock_timestamp()::timestamp(0)),
    pickup_suffix varchar(4) NOT NULL,
    pickup_code varchar(64) GENERATED ALWAYS AS (shelf_no || '-' || layer_no::text || '-' || pickup_suffix) STORED NOT NULL,
    parcel_status smallint NOT NULL DEFAULT (0),
    keep_hours integer NOT NULL,
    expire_time timestamp(0) NOT NULL,
    remind_time timestamp(0) NOT NULL,
    shelved_time timestamp(0) NULL,
    is_occupying boolean NOT NULL DEFAULT (FALSE),
    exception_type smallint NULL,
    exception_record text NULL,
    exception_status smallint NULL,
    responsible_party text NULL,
    return_reason smallint NULL,
    return_time timestamp(0) NULL,
    CONSTRAINT pk_parcel PRIMARY KEY (parcel_id),
    CONSTRAINT fk_parcel_1 FOREIGN KEY (recipient_id)
        REFERENCES public.user_account (user_id),
    CONSTRAINT fk_parcel_2 FOREIGN KEY (shelf_no, layer_no)
        REFERENCES public.shelf_location (shelf_no, layer_no),
    CONSTRAINT ck_parcel_recipient_mobile CHECK (recipient_mobile ~ '^1[3-9][0-9]{9}$'),
    CONSTRAINT ck_parcel_packaging_status CHECK (packaging_status IN (0,1)),
    CONSTRAINT ck_parcel_pickup_suffix CHECK (pickup_suffix ~ '^[0-9]{4}$'),
    CONSTRAINT ck_parcel_parcel_status CHECK (parcel_status IN (0,2,3)),
    CONSTRAINT ck_parcel_keep_hours CHECK (keep_hours > 0),
    CONSTRAINT ck_parcel_expire_time CHECK (expire_time = inbound_time + keep_hours * INTERVAL '1 hour'),
    CONSTRAINT ck_parcel_remind_time CHECK (remind_time > inbound_time AND remind_time <= expire_time),
    CONSTRAINT ck_parcel_shelved_time CHECK (shelved_time IS NULL OR shelved_time >= inbound_time),
    CONSTRAINT ck_parcel_exception_type CHECK (exception_type IS NULL OR exception_type IN (0,1,2,3)),
    CONSTRAINT ck_parcel_exception_status CHECK (exception_status IS NULL OR exception_status IN (0,1,2,3)),
    CONSTRAINT ck_parcel_return_reason CHECK (return_reason IS NULL OR return_reason IN (0,1)),
    CONSTRAINT ck_parcel_return CHECK ((parcel_status=3 AND return_reason IS NOT NULL AND return_time IS NOT NULL AND return_time>=inbound_time) OR (parcel_status<>3 AND return_reason IS NULL AND return_time IS NULL)),
    CONSTRAINT ck_parcel_occupancy CHECK ((is_occupying = FALSE OR shelved_time IS NOT NULL) AND (parcel_status NOT IN (2,3) OR is_occupying = FALSE)),
    CONSTRAINT ck_parcel_exception CHECK ((exception_type IS NULL AND exception_status IS NULL AND exception_record IS NULL AND responsible_party IS NULL) OR (exception_type IS NOT NULL AND exception_status IS NOT NULL AND exception_record IS NOT NULL))
);
CREATE UNIQUE INDEX ux_parcel_waybill
    ON public.parcel (carrier_name, waybill_no);
CREATE UNIQUE INDEX ux_parcel_pickup
    ON public.parcel (shelf_no, layer_no, pickup_suffix)
    WHERE parcel_status = 0;
CREATE INDEX ix_parcel_recipient
    ON public.parcel (recipient_id, parcel_status);
CREATE INDEX ix_parcel_retention
    ON public.parcel (parcel_status, expire_time, remind_time);
CREATE INDEX ix_parcel_location
    ON public.parcel (shelf_no, layer_no, is_occupying);

CREATE TABLE public.inbound_photo (
    photo_id bigint GENERATED ALWAYS AS IDENTITY NOT NULL,
    parcel_id varchar(32) NOT NULL,
    photo_ref varchar(500) NOT NULL,
    photo_time timestamp(0) NOT NULL DEFAULT (clock_timestamp()::timestamp(0)),
    CONSTRAINT pk_inbound_photo PRIMARY KEY (photo_id),
    CONSTRAINT fk_inbound_photo_1 FOREIGN KEY (parcel_id)
        REFERENCES public.parcel (parcel_id)
);
CREATE INDEX ix_photo_parcel
    ON public.inbound_photo (parcel_id);

CREATE TABLE public.pickup_record (
    pickup_id bigint GENERATED ALWAYS AS IDENTITY NOT NULL,
    parcel_id varchar(32) NOT NULL,
    picker_id varchar(32) NULL,
    pickup_method smallint NOT NULL,
    photo_ref varchar(500) NULL,
    picker_relation smallint NULL,
    register_time timestamp(0) NOT NULL DEFAULT (clock_timestamp()::timestamp(0)),
    oper_id varchar(32) NULL,
    CONSTRAINT pk_pickup_record PRIMARY KEY (pickup_id),
    CONSTRAINT fk_pickup_record_1 FOREIGN KEY (parcel_id)
        REFERENCES public.parcel (parcel_id),
    CONSTRAINT fk_pickup_record_2 FOREIGN KEY (picker_id)
        REFERENCES public.user_account (user_id),
    CONSTRAINT fk_pickup_record_3 FOREIGN KEY (oper_id)
        REFERENCES public.operator (oper_id),
    CONSTRAINT ck_pickup_record_pickup_method CHECK (pickup_method IN (0,1,3)),
    CONSTRAINT ck_pickup_record_picker_relation CHECK (picker_relation IN (0,1)),
    CONSTRAINT ck_pickup_record_photo CHECK (pickup_method=3 OR photo_ref IS NOT NULL),
    CONSTRAINT ck_pickup_record_oper CHECK (pickup_method=0 OR oper_id IS NOT NULL),
    CONSTRAINT ck_pickup_record_picker CHECK ((pickup_method=3 OR (picker_id IS NOT NULL AND picker_relation IS NOT NULL)) AND (picker_id IS NOT NULL OR picker_relation IS NULL))
);
CREATE UNIQUE INDEX ux_pickup_parcel
    ON public.pickup_record (parcel_id);

CREATE TABLE public.send_order (
    order_id varchar(32) NOT NULL DEFAULT (replace(gen_random_uuid()::text, '-', '')),
    sender_id varchar(32) NOT NULL,
    carrier_name varchar(60) NOT NULL,
    tariff_id integer NULL,
    item_type varchar(100) NOT NULL,
    sender_name varchar(50) NOT NULL,
    sender_mobile varchar(11) NOT NULL,
    receiver_name varchar(50) NOT NULL,
    receiver_mobile varchar(11) NOT NULL,
    receiver_address varchar(300) NOT NULL,
    estimated_fee numeric(10,2) NULL,
    send_code varchar(32) NOT NULL,
    order_status smallint NOT NULL DEFAULT (0),
    order_time timestamp(0) NOT NULL DEFAULT (clock_timestamp()::timestamp(0)),
    arrival_time timestamp(0) NULL,
    identity_result smallint NULL,
    inspection_result smallint NULL,
    actual_weight numeric(10,3) NULL,
    actual_fee numeric(10,2) NULL,
    pay_time timestamp(0) NULL,
    waybill_no varchar(64) NULL,
    collect_time timestamp(0) NULL,
    arrival_limit_hours integer NOT NULL,
    arrival_deadline timestamp(0) NOT NULL,
    cancel_reason smallint NULL,
    CONSTRAINT pk_send_order PRIMARY KEY (order_id),
    CONSTRAINT fk_send_order_1 FOREIGN KEY (sender_id)
        REFERENCES public.user_account (user_id),
    CONSTRAINT fk_send_order_2 FOREIGN KEY (tariff_id)
        REFERENCES public.tariff_standard (tariff_id),
    CONSTRAINT ck_send_order_sender_mobile CHECK (sender_mobile ~ '^1[3-9][0-9]{9}$'),
    CONSTRAINT ck_send_order_receiver_mobile CHECK (receiver_mobile ~ '^1[3-9][0-9]{9}$'),
    CONSTRAINT ck_send_order_estimated_fee CHECK (estimated_fee IS NULL OR estimated_fee >= 0),
    CONSTRAINT ck_send_order_order_status CHECK (order_status IN (0,1,2,3,4)),
    CONSTRAINT ck_send_order_arrival_time CHECK (arrival_time IS NULL OR arrival_time >= order_time),
    CONSTRAINT ck_send_order_identity_result CHECK (identity_result IS NULL OR identity_result IN (0,1)),
    CONSTRAINT ck_send_order_inspection_result CHECK (inspection_result IS NULL OR inspection_result IN (0,1)),
    CONSTRAINT ck_send_order_actual_weight CHECK (actual_weight IS NULL OR actual_weight > 0),
    CONSTRAINT ck_send_order_actual_fee CHECK (actual_fee IS NULL OR actual_fee >= 0),
    CONSTRAINT ck_send_order_arrival_limit_hours CHECK (arrival_limit_hours > 0),
    CONSTRAINT ck_send_order_arrival_deadline CHECK (arrival_deadline=order_time + arrival_limit_hours * INTERVAL '1 hour'),
    CONSTRAINT ck_send_order_cancel_reason CHECK (cancel_reason IS NULL OR cancel_reason IN (0,1)),
    CONSTRAINT ck_send_order_estimate CHECK (estimated_fee IS NULL OR tariff_id IS NOT NULL),
    CONSTRAINT ck_send_order_arrived CHECK ((identity_result IS NULL AND inspection_result IS NULL AND actual_weight IS NULL AND actual_fee IS NULL) OR arrival_time IS NOT NULL),
    CONSTRAINT ck_send_order_charge CHECK (actual_fee IS NULL OR (identity_result IS NOT NULL AND identity_result=1 AND inspection_result IS NOT NULL AND inspection_result=1 AND actual_weight IS NOT NULL)),
    CONSTRAINT ck_send_order_payment CHECK ((order_status IN (0,3,4) AND pay_time IS NULL) OR (order_status IN (1,2) AND pay_time IS NOT NULL AND actual_fee IS NOT NULL AND arrival_time IS NOT NULL AND pay_time>=arrival_time)),
    CONSTRAINT ck_send_order_waybill CHECK (waybill_no IS NULL OR order_status IN (1,2)),
    CONSTRAINT ck_send_order_collect CHECK ((order_status=2 AND collect_time IS NOT NULL AND waybill_no IS NOT NULL AND pay_time IS NOT NULL AND collect_time>=pay_time) OR (order_status<>2 AND collect_time IS NULL)),
    CONSTRAINT ck_send_order_cancel CHECK ((order_status=3 AND cancel_reason IS NOT NULL) OR (order_status<>3 AND cancel_reason IS NULL)),
    CONSTRAINT ck_send_order_timeout CHECK (cancel_reason IS NULL OR cancel_reason<>1 OR arrival_time IS NULL),
    CONSTRAINT ck_send_order_reject CHECK ((inspection_result IS NULL OR inspection_result<>0 OR order_status=4) AND (order_status<>4 OR (inspection_result IS NOT NULL AND inspection_result=0)))
);
CREATE UNIQUE INDEX ux_send_code
    ON public.send_order (send_code);
CREATE UNIQUE INDEX ux_send_waybill
    ON public.send_order (carrier_name, waybill_no)
    WHERE waybill_no IS NOT NULL;
CREATE INDEX ix_send_sender
    ON public.send_order (sender_id, order_time);
CREATE INDEX ix_send_timeout
    ON public.send_order (order_status, arrival_time, arrival_deadline);