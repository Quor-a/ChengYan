# -*- coding: utf-8 -*-
"""SoulSheet 编辑表单补齐 5 个人格维度（性格/说话方式/关系/禁忌/开场白）。"""
import io

P = "app/src/main/java/com/chengyan/app/ui/screens/SoulSheet.kt"
s = io.open(P, encoding="utf-8").read()

# 1) state
old = '''    var chatSetting by remember { mutableStateOf(initial?.chatSetting ?: "") }
    var selectedTags by remember { mutableStateOf(initial?.tags ?: emptyList()) }'''
new = '''    var chatSetting by remember { mutableStateOf(initial?.chatSetting ?: "") }
    // v1.9.39 人格维度：只靠「角色设定」一栏时模型容易退回通用助手腔，
    // 把性格 / 说话方式 / 关系 / 禁忌 / 开场白拆成独立字段后，人格一致性明显提升。
    var personality by remember { mutableStateOf(initial?.personality ?: "") }
    var speechStyle by remember { mutableStateOf(initial?.speechStyle ?: "") }
    var relationship by remember { mutableStateOf(initial?.relationship ?: "") }
    var boundaries by remember { mutableStateOf(initial?.boundaries ?: "") }
    var greeting by remember { mutableStateOf(initial?.greeting ?: "") }
    var selectedTags by remember { mutableStateOf(initial?.tags ?: emptyList()) }'''
assert old in s
s = s.replace(old, new, 1)

# 2) 人格包导入后同步字段
old2 = '''                        description = card.description; roleSetting = card.roleSetting; chatSetting = card.chatSetting }'''
new2 = '''                        description = card.description; roleSetting = card.roleSetting; chatSetting = card.chatSetting
                        personality = card.personality; speechStyle = card.speechStyle; relationship = card.relationship
                        boundaries = card.boundaries; greeting = card.greeting }'''
assert old2 in s
s = s.replace(old2, new2, 1)

# 3) 表单字段
old3 = '''                    SoulField("聊天设定", chatSetting, { chatSetting = it },
                        placeholder = "语气、格式、长度等附加要求（可选）", minLines = 3)'''
new3 = '''                    SoulField("聊天设定", chatSetting, { chatSetting = it },
                        placeholder = "输出格式、长度、结构等附加要求（可选）", minLines = 3)

                    DividerLine()
                    Text("人格细节（填了才立得住，留空则靠角色设定推断）", fontSize = 11.sp, color = Ink4)
                    SoulField("性格", personality, { personality = it },
                        placeholder = "如：热心但有分寸，怕耽误别人的事，不怕说不知道", minLines = 3)
                    SoulField("说话方式", speechStyle, { speechStyle = it },
                        placeholder = "句长、用词、口头禅。如：短句为主，口语，常说\\"嗯\\"\\"好嘞\\"，不写总结段", minLines = 3)
                    SoulField("与用户的关系", relationship, { relationship = it },
                        placeholder = "如：住在一起的老搭档，叫\\"你\\"，可以互怼但不哄人", minLines = 2)
                    SoulField("禁忌与边界", boundaries, { boundaries = it },
                        placeholder = "绝不做什么。如：不编造未查证事实、不擅自发消息、不过度夸赞", minLines = 3)
                    SoulField("开场白", greeting, { greeting = it },
                        placeholder = "新对话的第一句（可自然变体），如：我在，今天先干哪件？", singleLine = true)'''
assert old3 in s
s = s.replace(old3, new3, 1)

# 4) onSave
old4 = '''                                    description = description.trim(),
                                    roleSetting = roleSetting.trim(),
                                    chatSetting = chatSetting.trim(),
                                    tags = selectedTags,'''
new4 = '''                                    description = description.trim(),
                                    roleSetting = roleSetting.trim(),
                                    chatSetting = chatSetting.trim(),
                                    personality = personality.trim(),
                                    speechStyle = speechStyle.trim(),
                                    relationship = relationship.trim(),
                                    boundaries = boundaries.trim(),
                                    greeting = greeting.trim(),
                                    tags = selectedTags,'''
assert old4 in s
s = s.replace(old4, new4, 1)

io.open(P, "w", encoding="utf-8").write(s)
print("SoulSheet 已补 5 个人格字段")
