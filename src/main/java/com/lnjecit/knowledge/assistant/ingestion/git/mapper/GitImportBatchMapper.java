package com.lnjecit.knowledge.assistant.ingestion.git.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.lnjecit.knowledge.assistant.ingestion.git.entity.GitImportBatch;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface GitImportBatchMapper extends BaseMapper<GitImportBatch> {}
