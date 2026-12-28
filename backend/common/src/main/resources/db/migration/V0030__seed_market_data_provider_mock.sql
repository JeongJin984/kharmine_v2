-- 모의 시세 제공자 (P0). 실제 제공자는 P1에서 추가한다. 다시 실행해도 중복되지 않는다.
INSERT IGNORE INTO market_data_provider (id, code, mode, capabilities, active)
VALUES (UUID_TO_BIN('018f0000-0000-7000-8000-000000000301'), 'MOCK', 'MOCK',
        JSON_OBJECT('supportedMarkets', JSON_ARRAY('XKRX', 'XNAS'), 'supportsFx', TRUE, 'requestsPerSecond', 10), TRUE);
