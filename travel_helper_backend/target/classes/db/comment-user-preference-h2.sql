-- 给已存在的用户偏好表补齐中文注释（H2）。
--
-- 背景：Hibernate 的 ddl-auto=update 只会给「新建的表/列」写注释，
-- 不会给已经存在的列补注释。新库/重建表不需要执行本脚本；
-- 只有在你已经有 data/travelhelper.mv.db、想让旧表也显示注释时，
-- 在 H2 控制台（http://localhost:8080/h2-console）里整段执行一次即可。
-- 注意：destination_city 是新加的列，先重启应用让 Hibernate 加上该列，再执行本脚本。

COMMENT ON TABLE user_preference IS '用户偏好：一个用户一行，跨会话共享';

COMMENT ON COLUMN user_preference.id IS '主键';
COMMENT ON COLUMN user_preference.user_id IS '用户标识：认证主体的 sub，跨会话不变';
COMMENT ON COLUMN user_preference.departure_city IS '出发地城市；NULL 表示用户没说过';
COMMENT ON COLUMN user_preference.destination_city IS '目的地城市；NULL 表示用户没说过';
COMMENT ON COLUMN user_preference.pace IS '行程节奏：RELAXED 轻松 / BALANCED 适中 / PACKED 紧凑';
COMMENT ON COLUMN user_preference.companion_type IS '同行人类型：SOLO 独自 / COUPLE 情侣 / FAMILY 家庭 / FRIENDS 朋友 / COLLEAGUES 同事';
COMMENT ON COLUMN user_preference.adult_count IS '同行成人数';
COMMENT ON COLUMN user_preference.child_count IS '同行儿童数';
COMMENT ON COLUMN user_preference.budget_level IS '预算档位：ECONOMY 经济 / COMFORT 舒适 / LUXURY 奢华';
COMMENT ON COLUMN user_preference.budget_note IS '预算补充说明，如「不含机票」「人均 3000」';
COMMENT ON COLUMN user_preference.last_conversation_id IS '最后一次更新偏好的会话 ID，仅用于溯源';
COMMENT ON COLUMN user_preference.version IS '乐观锁版本号';
COMMENT ON COLUMN user_preference.created_at IS '创建时间';
COMMENT ON COLUMN user_preference.updated_at IS '最后更新时间';

COMMENT ON TABLE user_preference_interest IS '用户兴趣标签（多值）';
COMMENT ON COLUMN user_preference_interest.preference_id IS '关联 user_preference.id';
COMMENT ON COLUMN user_preference_interest.interest IS '兴趣标签，如 美食 / 博物馆 / 自然风光';

COMMENT ON TABLE user_preference_dietary IS '用户忌口 / 饮食限制（多值）';
COMMENT ON COLUMN user_preference_dietary.preference_id IS '关联 user_preference.id';
COMMENT ON COLUMN user_preference_dietary.dietary IS '忌口 / 饮食限制，如 不吃辣 / 素食 / 海鲜过敏';
