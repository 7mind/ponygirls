package chronicle

import chronicle.api.SearchMode
import java.nio.charset.StandardCharsets.UTF_8
import java.time.{Instant, LocalDate, ZoneOffset}
import java.util.Locale
import scala.collection.mutable

private[chronicle] object ExpressionSyntax {
  import BooleanExpression.*

  /** The expressions of a kind of view: one grammar, read by one of two rules (owner decisions Q111 and Q112).
    *
    * An ''item'' is a bare word or a quoted phrase that is no field's name or value. A ''run'' is a longest sequence of
    * items and fields (the mode directive among them) that stand together without a written operator: a written AND, OR
    * or NOT, a parenthesis and a brace end a run, the operand of a NOT is no part of one, and the content of a group is
    * read by itself. */
  enum Dialect {
    /** The Archive and Search views. AND, OR and NOT are operators only when written in capitals, unquoted and
      * unescaped; in any other spelling they are words. `mode:` is the directive of the expression's search mode. The
      * items of a run are ONE text operand, a term, in the order typed, unless the directive says `lexical`, where every
      * item is a term of its own. A field of a run stays a field: it does not end the run and is no part of the term,
      * which stands in the conjunction where its first item stood.
      *
      * The bounds are those of the reading that applies: at most [[maximumTextOperands]] distinct terms,
      * [[maximumNodes]] nodes of the tree (a term is one) and [[maximumTermCharacters]] characters a term's text. */
    case Archive
    /** The Activity views. AND, OR and NOT are operators in any letter case, there is no mode directive, and every item
      * is a term of its own. */
    case Activity
  }

  final case class Location(input: String, offset: Int) {
    def invalid(detail: String): Nothing =
      throw DomainError("invalid",s"$detail at character ${input.codePointCount(0,offset)}")
  }

  final case class Field(name: String, value: String, location: Location, valueLocation: Location) {
    def instant: Instant = {
      try {
        if(value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) LocalDate.parse(value).atStartOfDay(ZoneOffset.UTC).toInstant
        else Instant.parse(value)
      } catch { case _: java.time.DateTimeException => valueLocation.invalid("invalid date or Instant") }
    }
  }

  /** `terms`: the distinct text operands of `expression`, in the order of their first occurrence; a text node of the
    * tree holds its term's name ([[TextTerm.name]]). */
  final case class Parsed[P](expression: BooleanExpression[P], mode: Option[SearchMode], terms: List[TextTerm])

  private val maximumExpressionBytes=4096
  private val maximumTokens=128
  private val maximumNodes=64
  private val maximumNesting=16
  private val maximumTextOperands=16
  private val maximumLiteralBytes=512
  /** The bound of an MCP query's text (SearchPolicy.validateQuery), in the same measure: a term's text is embedded as
    * such a query's is. */
  private val maximumTermCharacters=2048

  def parse[P](input: String, dialect: Dialect, resolve: Field => P): Parsed[P] = new Parser(input,dialect,resolve).parse()

  /** The operator that a bare word is in a dialect, as `AND`, `OR` or `NOT`; none for a word. `word` is what was typed,
    * unquoted and without an escape. This is the one place where the server decides an operator's spelling: the parser
    * and the hint index (ExpressionHintContext) both ask it. It knows the dialect and nothing of the expression: the
    * rule is the same in every mode. */
  def operator(word: String, dialect: Dialect): Option[String] =
    Some(if(dialect==Dialect.Activity) word.toUpperCase(Locale.ROOT) else word).filter(operators)
  private val operators=Set("AND","OR","NOT")

  private enum Kind {
    case Literal(value: String, quoted: Boolean, escaped: Boolean)
    case Colon, OpenParen, CloseParen, OpenBrace, CloseBrace, And, Or, Not
  }
  private final case class Token(kind: Kind, start: Int, end: Int)

  /** An expression as it was typed, before its items are made terms: what stands together, and what a written AND or a
    * group keeps apart. `start` is the offset an error of the node is reported at. */
  private enum Syntax[+P] {
    /** No operand: the mode directive, and the empty expression. */
    case Empty extends Syntax[Nothing]
    case Item(text: String, quoted: Boolean, start: Int) extends Syntax[Nothing]
    case Atom(predicate: P, start: Int)
    case Negation(value: Syntax[P], start: Int)
    /** What parentheses or braces enclose. */
    case Group(value: Syntax[P])
    /** `first` and then each operand that follows it, by a written AND or by standing next to it. */
    case Chain(first: Syntax[P], rest: List[Link[P]])
    case Either(left: Syntax[P], right: Syntax[P], start: Int)
  }
  private final case class Link[+P](written: Boolean, start: Int, operand: Syntax[P])

  private final class Parser[P](input: String, dialect: Dialect, resolve: Field => P) {
    private val tokens=mutable.ArrayBuffer.empty[Token]
    private var position=0
    private var current=0
    private var directive: Option[(SearchMode,Int)]=None
    /** The bounds of the reading in which every item is a term, counted while the expression is parsed, in the order
      * and at the offsets at which its tree is built. For the Activity views that is the reading, and an expression
      * beyond a bound is refused where it is exceeded. An Archive expression may still be read by runs, which has its own
      * count ([[Reading]]): its first refusal waits here until the mode is known. */
    private val itemTexts=mutable.HashSet.empty[String]
    private var itemNodes=0
    private var itemRefusal: Option[(Int,String)]=None

    private def invalid(offset: Int, detail: String): Nothing =
      Location(input,offset).invalid(detail)

    private def boundary(): Unit = {
      var offset=0
      var bytes=0
      while(offset<input.length) {
        val char=input.charAt(offset)
        if(char=='\u0000') invalid(offset,"NUL is not permitted")
        if(Character.isLowSurrogate(char) || (Character.isHighSurrogate(char) && (offset+1==input.length || !Character.isLowSurrogate(input.charAt(offset+1)))))
          invalid(offset,"non-scalar Unicode")
        val scalar=input.codePointAt(offset)
        bytes+=(if(scalar<=0x7f) 1 else if(scalar<=0x7ff) 2 else if(scalar<=0xffff) 3 else 4)
        if(bytes>maximumExpressionBytes) invalid(offset,"expression byte limit exceeded")
        offset+=Character.charCount(scalar)
      }
    }

    private def add(kind: Kind, start: Int): Unit = {
      if(tokens.size==maximumTokens) invalid(start,"token limit exceeded")
      tokens+=Token(kind,start,position)
    }

    private def whitespace(char: Char): Boolean = Character.isWhitespace(char) || Character.isSpaceChar(char)
    private def separator(char: Char): Boolean = whitespace(char) || ":(){}\"".contains(char)
    private def literal(value: String, offset: Int): String = {
      if(value.isEmpty) invalid(offset,"empty operand")
      if(value.getBytes(UTF_8).length>maximumLiteralBytes) invalid(offset,"literal byte limit exceeded")
      value
    }

    private def unicodeEscape(offset: Int): Char = {
      if(position+4>input.length) invalid(offset,"incomplete Unicode escape")
      var value=0
      var digit=0
      while(digit<4) {
        val char=input.charAt(position)
        val hex=if(char>='0' && char<='9') char-'0' else if(char>='a' && char<='f') char-'a'+10 else if(char>='A' && char<='F') char-'A'+10 else -1
        if(hex<0) invalid(position,"invalid Unicode escape")
        value=value*16+hex
        position+=1
        digit+=1
      }
      value.toChar
    }

    private def quoted(): String = {
      val start=position
      val value=new java.lang.StringBuilder
      position+=1
      while(position<input.length && input.charAt(position)!='"') {
        val char=input.charAt(position)
        if(char=='\\') {
          val escape=position
          position+=1
          if(position==input.length) invalid(escape,"incomplete escape")
          val escaped=input.charAt(position)
          position+=1
          escaped match {
            case '"' => value.append('"')
            case '\\' => value.append('\\')
            case '/' => value.append('/')
            case 'b' => value.append('\b')
            case 'f' => value.append('\f')
            case 'n' => value.append('\n')
            case 'r' => value.append('\r')
            case 't' => value.append('\t')
            case 'u' =>
              val decoded=unicodeEscape(escape)
              if(decoded=='\u0000') invalid(escape,"NUL is not permitted")
              if(Character.isLowSurrogate(decoded)) invalid(escape,"non-scalar Unicode escape")
              value.append(decoded)
              if(Character.isHighSurrogate(decoded)) {
                if(position+2>input.length || input.charAt(position)!='\\' || input.charAt(position+1)!='u') invalid(escape,"non-scalar Unicode escape")
                position+=2
                val low=unicodeEscape(escape)
                if(!Character.isLowSurrogate(low)) invalid(escape,"non-scalar Unicode escape")
                value.append(low)
              }
            case _ => invalid(escape,"invalid JSON escape")
          }
        } else {
          if(Character.isISOControl(char)) invalid(position,"raw control character in literal")
          value.append(char)
          position+=1
        }
      }
      if(position==input.length) invalid(start,"unterminated quote")
      position+=1
      if(position<input.length && !separator(input.charAt(position))) invalid(position,"missing separator after quote")
      literal(value.toString,start)
    }

    private def word(): Kind = {
      val start=position
      val value=new java.lang.StringBuilder
      var escaped=false
      while(position<input.length && !separator(input.charAt(position))) {
        val char=input.charAt(position)
        if(char=='\\') {
          escaped=true
          val escape=position
          position+=1
          if(position==input.length) invalid(escape,"incomplete escape")
          if(Character.isISOControl(input.charAt(position))) invalid(position,"raw control character in escape")
          val scalar=input.codePointAt(position)
          value.appendCodePoint(scalar)
          position+=Character.charCount(scalar)
        } else {
          if(Character.isISOControl(char)) invalid(position,"raw control character in literal")
          value.append(char)
          position+=1
        }
      }
      if(position<input.length && input.charAt(position)=='"') invalid(position,"missing separator before quote")
      val decoded=literal(value.toString,start)
      if(escaped) Kind.Literal(decoded,false,true)
      else operator(decoded,dialect) match {
        case Some("AND") => Kind.And
        case Some("OR") => Kind.Or
        case Some(_) => Kind.Not
        case None => Kind.Literal(decoded,false,false)
      }
    }

    private def tokenize(): Unit = {
      while(position<input.length) {
        val start=position
        val char=input.charAt(position)
        if(Character.isISOControl(char) && char!='\t' && char!='\r' && char!='\n') invalid(position,"raw control character")
        if(whitespace(char)) position+=1
        else char match {
          case ':' => position+=1; add(Kind.Colon,start)
          case '(' => position+=1; add(Kind.OpenParen,start)
          case ')' => position+=1; add(Kind.CloseParen,start)
          case '{' => position+=1; add(Kind.OpenBrace,start)
          case '}' => position+=1; add(Kind.CloseBrace,start)
          case '"' => val value=quoted(); add(Kind.Literal(value,true,false),start)
          case _ => val kind=word(); add(kind,start)
        }
      }
    }

    private def offset: Int = if(current<tokens.size) tokens(current).start else input.length
    private def at(kind: Kind): Boolean = current<tokens.size && tokens(current).kind==kind
    private def take(): Token = { val token=tokens(current); current+=1; token }
    private def refuse(location: Int, detail: String): Unit =
      if(dialect==Dialect.Activity) invalid(location,detail) else if(itemRefusal.isEmpty) itemRefusal=Some((location,detail))
    /** One node of the tree of the reading in which every item is a term. */
    private def node(location: Int): Unit = {
      itemNodes+=1
      if(itemNodes>maximumNodes) refuse(location,"AST node limit exceeded")
    }
    private def nested(depth: Int, location: Int): Int = {
      if(depth==maximumNesting) invalid(location,"nesting limit exceeded")
      depth+1
    }

    private def or(depth: Int): Syntax[P] = {
      var expression=and(depth)
      var disjunction=false
      while(at(Kind.Or)) {
        disjunction=true
        val operator=take()
        expression=Syntax.Either(expression,and(depth),operator.start)
        node(operator.start)
      }
      if(disjunction && depth==0) directive.foreach { case (_,location) => invalid(location,"mode directive is not permitted under OR") }
      expression
    }

    private def startsUnary: Boolean = current<tokens.size && (tokens(current).kind match {
      case Kind.Literal(_,_,_) | Kind.Not | Kind.OpenParen | Kind.OpenBrace => true
      case _ => false
    })

    private def and(depth: Int): Syntax[P] = {
      val first=unary(depth)
      // Whether what was read so far is no operand: a conjunction with the directive is its other side, and no node.
      var empty=first==Syntax.Empty
      val rest=List.newBuilder[Link[P]]
      while(at(Kind.And) || startsUnary) {
        val location=offset
        val written=at(Kind.And)
        if(written) take()
        val operand=unary(depth)
        if(!empty && operand!=Syntax.Empty) node(location)
        empty=empty && operand==Syntax.Empty
        rest+=Link(written,location,operand)
      }
      val following=rest.result()
      if(following.isEmpty) first else Syntax.Chain(first,following)
    }

    private def unary(depth: Int): Syntax[P] = {
      if(at(Kind.Not)) {
        val operator=take()
        val negated=Syntax.Negation(unary(nested(depth,operator.start)),operator.start)
        node(operator.start)
        negated
      } else primary(depth)
    }

    private def primary(depth: Int): Syntax[P] = {
      if(current==tokens.size) invalid(offset,"missing operand")
      tokens(current).kind match {
        case Kind.OpenParen | Kind.OpenBrace =>
          val open=take()
          val expression=or(nested(depth,open.start))
          val close=if(open.kind==Kind.OpenParen) Kind.CloseParen else Kind.CloseBrace
          if(!at(close)) invalid(offset,"missing or mismatched closing delimiter")
          take()
          Syntax.Group(expression)
        case Kind.Literal(value,quoted,escaped) =>
          val token=take()
          if(at(Kind.Colon)) {
            if(quoted || escaped) invalid(offset,"field name must be unquoted and unescaped")
            take()
            field(value,token.start,depth)
          } else {
            itemTexts+=value
            if(itemTexts.size>maximumTextOperands) refuse(token.start,"distinct text operand limit exceeded")
            node(token.start)
            Syntax.Item(value,quoted,token.start)
          }
        case _ => invalid(offset,"expected operand")
      }
    }

    private def fieldValue(): (String,Int) = {
      if(current==tokens.size) invalid(offset,"missing field value")
      val token=take()
      token.kind match {
        case Kind.Literal(value,quoted,_) =>
          val decoded=new java.lang.StringBuilder(value)
          var end=token.end
          // Colons inside an unquoted field value retain ISO Instant and other literal syntax.
          while(!quoted && at(Kind.Colon) && offset==end) {
            val colon=take()
            if(current==tokens.size || offset!=colon.end) invalid(colon.start,"missing literal after colon")
            val part=take()
            part.kind match {
              case Kind.Literal(value,false,_) => decoded.append(':').append(value); end=part.end
              case _ => invalid(part.start,"expected unquoted literal after colon")
            }
          }
          (literal(decoded.toString,token.start),token.start)
        case _ => invalid(token.start,"missing field value")
      }
    }

    private def field(name: String, location: Int, depth: Int): Syntax[P] = {
      val (value,valueLocation)=fieldValue()
      val atom=Field(name.toLowerCase(Locale.ROOT),value,Location(input,location),Location(input,valueLocation))
      if(atom.name=="mode") {
        if(dialect==Dialect.Activity) invalid(location,"mode directive is not permitted")
        if(directive.nonEmpty) invalid(location,"duplicate mode directive")
        if(depth!=0) invalid(location,"mode directive must be outside grouping and NOT")
        val mode=value.toLowerCase(Locale.ROOT) match {
          case "lexical" => SearchMode.Lexical
          case "semantic" => SearchMode.Semantic
          case "hybrid" => SearchMode.Hybrid
          case _ => invalid(valueLocation,"invalid mode")
        }
        directive=Some((mode,location))
        Syntax.Empty
      } else {
        val predicate=resolve(atom)
        node(location)
        Syntax.Atom(predicate,location)
      }
    }

    /** The tree of an expression as typed. `runs`: the items of a run are one term, and the bounds are counted here, of
      * the tree this builds; without it every item is a term, and the bounds were counted as the expression was parsed. */
    private final class Reading(runs: Boolean) {
      val terms=mutable.LinkedHashMap.empty[String,TextTerm]
      private var nodes=0
      private def node(expression: BooleanExpression[P], location: Int): BooleanExpression[P] = {
        nodes+=1
        if(runs && nodes>maximumNodes) invalid(location,"AST node limit exceeded")
        expression
      }
      private def conjunction(left: BooleanExpression[P], right: BooleanExpression[P], location: Int): BooleanExpression[P] = (left,right) match {
        case (True,_) => right
        case (_,True) => left
        case _ => node(And(left,right),location)
      }
      private def term(items: List[Syntax.Item]): BooleanExpression[P] = {
        val location=items.head.start
        val value=TextTerm(items.map(item => TextItem(item.text,item.quoted)))
        if(runs && value.text.length>maximumTermCharacters) invalid(location,"text term character limit exceeded")
        if(!terms.contains(value.name)) {
          terms(value.name)=value
          if(runs && terms.size>maximumTextOperands) invalid(location,"distinct text operand limit exceeded")
        }
        node(Text(value.name),location)
      }
      def tree(syntax: Syntax[P]): BooleanExpression[P] = syntax match {
        case Syntax.Empty => True
        case item: Syntax.Item => term(List(item))
        case Syntax.Atom(predicate,start) => node(BooleanExpression.Field(predicate),start)
        case Syntax.Negation(value,start) => node(Not(tree(value)),start)
        case Syntax.Group(value) => tree(value)
        case Syntax.Either(left,right,start) => val first=tree(left); node(Or(first,tree(right)),start)
        case Syntax.Chain(first,rest) =>
          if(runs) conjunctionOfRuns(Link(true,0,first)::rest)
          else rest.foldLeft(tree(first))((left,link) => conjunction(left,tree(link.operand),link.start))
      }
      /** A chain read by runs. A written AND ends the run before it; an operand that is no item and no field (a NOT with
        * its operand, a group) ends it and stands by itself. Of a run, its items are one term, which stands where the
        * first of them stood, and each field stands where it stood. */
      private def conjunctionOfRuns(links: List[Link[P]]): BooleanExpression[P] = {
        var result: BooleanExpression[P]=True
        val run=mutable.ListBuffer.empty[Link[P]]
        def end(): Unit = {
          val items=run.toList.collect { case Link(_,_,item: Syntax.Item) => item }
          var placed=false
          run.foreach { link => link.operand match {
            case _: Syntax.Item => if(!placed) { placed=true; result=conjunction(result,term(items),link.start) }
            case atom @ Syntax.Atom(_,_) => result=conjunction(result,tree(atom),link.start)
            case _ => ()
          }}
          run.clear()
        }
        links.foreach { link =>
          if(link.written) end()
          link.operand match {
            case Syntax.Empty | Syntax.Item(_,_,_) | Syntax.Atom(_,_) => run+=link
            case other => end(); result=conjunction(result,tree(other),link.start)
          }
        }
        end()
        result
      }
    }

    def parse(): Parsed[P] = {
      boundary()
      tokenize()
      val syntax=if(tokens.isEmpty) Syntax.Empty else or(0)
      if(current!=tokens.size) invalid(offset,"unexpected token")
      val mode=directive.map(_._1)
      val runs=dialect==Dialect.Archive && !mode.contains(SearchMode.Lexical)
      if(!runs) itemRefusal.foreach((location,detail) => invalid(location,detail))
      val reading=new Reading(runs)
      val expression=reading.tree(syntax)
      Parsed(expression,mode,reading.terms.values.toList)
    }
  }
}
