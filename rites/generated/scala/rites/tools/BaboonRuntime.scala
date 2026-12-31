import _root_.baboon.runtime.shared.{AbstractBaboonConversions, AbstractBaboonJsonCodecs, AbstractBaboonUebaCodecs, Lazy}

package rites.tools {
  trait RequiredConversions {
      
  }
  
  class BaboonConversions(@scala.annotation.unused required: RequiredConversions) extends AbstractBaboonConversions {
      
  
      override def versionsFrom: List[String] = List()
      override def versionTo: String = "0.1.0"
  }
  
  object BaboonCodecsUeba extends AbstractBaboonUebaCodecs{
    register("rites.tools/:#ToolCost", Lazy(ToolCost_UEBACodec))
    register("rites.tools/:#ToolImage", Lazy(ToolImage_UEBACodec))
    register("rites.tools/:#ToolDetails", Lazy(ToolDetails_UEBACodec))
    register("rites.tools/:#Replacement", Lazy(Replacement_UEBACodec))
    register("rites.tools/:#Truncation", Lazy(Truncation_UEBACodec))
    register("rites.tools/:#ToolOutput", Lazy(ToolOutput_UEBACodec))
    register("rites.tools/:#TruncationLimit", Lazy(TruncationLimit_UEBACodec))
    register("rites.tools/:#ToolResult", Lazy(ToolResult_UEBACodec))
    register("rites.tools/:#ToolUsage", Lazy(ToolUsage_UEBACodec))
    register("rites.tools/:#ToolRequest", Lazy(ToolRequest_UEBACodec))
  }
  
  object BaboonCodecsJson extends AbstractBaboonJsonCodecs{
    register("rites.tools/:#ToolUsage", Lazy(ToolUsage_JsonCodec))
    register("rites.tools/:#Replacement", Lazy(Replacement_JsonCodec))
    register("rites.tools/:#ToolImage", Lazy(ToolImage_JsonCodec))
    register("rites.tools/:#ToolRequest", Lazy(ToolRequest_JsonCodec))
    register("rites.tools/:#ToolCost", Lazy(ToolCost_JsonCodec))
    register("rites.tools/:#ToolOutput", Lazy(ToolOutput_JsonCodec))
    register("rites.tools/:#Truncation", Lazy(Truncation_JsonCodec))
    register("rites.tools/:#TruncationLimit", Lazy(TruncationLimit_JsonCodec))
    register("rites.tools/:#ToolDetails", Lazy(ToolDetails_JsonCodec))
    register("rites.tools/:#ToolResult", Lazy(ToolResult_JsonCodec))
  }
}