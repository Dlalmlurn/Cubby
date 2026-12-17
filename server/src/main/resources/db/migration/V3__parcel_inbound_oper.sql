ALTER TABLE public.parcel
    ADD COLUMN inbound_oper_id varchar(32) NOT NULL,
    ADD CONSTRAINT fk_parcel_inbound_oper FOREIGN KEY (inbound_oper_id)
        REFERENCES public.operator (oper_id);
