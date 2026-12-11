package chronicle.storage.memory

import chronicle.*

import chronicle.api.*
import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID

private[chronicle] object MemoryMessageContext {
  /** `budget`: the context read's own (MessageContextPolicy.budget), which its caller charged the session's view. What is
    * charged here, as the port states (ContextReader): the anchor's locator, the sizes of the messages a side may reach,
    * a boundary for every message a side reads and the excerpts, each a row measured by ReadBudget.bytes. */
  def read(id: UUID,view: ContentView,messages: List[Message],anchor: Span,before: Int,after: Int,budget: ReadBudget): MessageContextResult = {
    def charge(rows: List[Json]): Unit = budget.admit(rows.map(ReadBudget.bytes).sum)
    def number(name: String,value: Int): (String,Json) = name -> Json.fromInt(value)
    val position=messages.indexWhere(_.id==anchor.messageId)
    val bytes=messages.map(_.text.getBytes(UTF_8)).toVector
    def boundary(p: Int,n: Int): Boolean = n>=0 && n<=bytes(p).length && (n==bytes(p).length || (bytes(p)(n)&192)!=128)
    charge(if(position<0) Nil else List(Json.obj(number("position",position),number("bytes",bytes(position).length),number("total",messages.size),"valid"->Json.fromBoolean(boundary(position,anchor.start) && boundary(position,anchor.end)))))
    Check(position>=0,"not-found","message not found")
    Check(boundary(position,anchor.start) && boundary(position,anchor.end),"invalid","invalid scalar boundary")
    List((-1,before),(1,after)).foreach { (direction,side) =>
      if(side>0) charge((1 to MessageContextPolicy.maximumAdjacentMessages).map(position+direction*_).filter(messages.indices.contains).map(p => Json.obj(number("position",p),number("bytes",bytes(p).length))).toList)
    }
    val ranges=scala.collection.mutable.Map(position -> (anchor.start,anchor.end))
    def walk(direction: Int,budget: Int): Unit = if(budget>0) {
      var p=position; var remaining=budget; var stopped=false
      while(p>=0 && p<messages.size && math.abs(p-position)<=MessageContextPolicy.maximumAdjacentMessages && !stopped) {
        val at=if(p==position) { if(direction<0) anchor.start else anchor.end } else if(direction<0) bytes(p).length else 0
        var outer=if(direction<0) math.max(0,at-remaining) else math.min(bytes(p).length,at+remaining)
        while(!boundary(p,outer)) outer-=direction
        charge(List(Json.obj(number("boundary",outer))))
        val (start,end)=ranges.getOrElse(p,(at,at))
        if(p==position || bytes(p).isEmpty || outer!=at) ranges(p)=if(direction<0) (outer,end) else (start,outer)
        remaining-=math.abs(outer-at)
        stopped=if(direction<0) outer>0 else outer<bytes(p).length
        p+=direction
      }
    }
    walk(-1,before); walk(1,after)
    val excerpts=ranges.toList.sortBy(_._1).map { (p,range) => ContextExcerpt(PassageSourceSpan(messages(p).id,p,range._1,range._2),messages(p).role,new String(bytes(p).slice(range._1,range._2),UTF_8)) }
    val first=excerpts.head.source; val last=excerpts.last.source
    val previous=if(first.start>0 || first.messagePosition>0) Some(Span(first.messageId,first.start,first.start)) else None
    val next=if(last.end<bytes(last.messagePosition).length || last.messagePosition<messages.size-1) Some(Span(last.messageId,last.end,last.end)) else None
    charge(excerpts.map(Wire.encode(ContextExcerpt.codecJson,_)))
    MessageContextPolicy.result(MessageContextResult(id,view,PassageSourceSpan(anchor.messageId,position,anchor.start,anchor.end),excerpts,previous,next))
  }
}
