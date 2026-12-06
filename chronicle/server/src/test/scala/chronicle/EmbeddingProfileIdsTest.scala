package chronicle

import java.nio.file.{Files,Path}
import java.util.concurrent.TimeUnit
import scala.jdk.CollectionConverters.*

/** The operator's script `scripts/embedding-profile-ids.py`
  * (docs/drafts/20261206-0100-chronicle-embedding-change-count-spec.md, CC.R18; its case CC.N14): the ids of an index
  * profile and of its embedding space under model identity v1 and v2, from the members that the operator gives. The
  * script runs as the operator runs it, with python3, and reads no database: this suite has none.
  *
  * Its v2 ids are held to the server's, for a configuration of the fixtures, by `IndexProfileCatalog.current`. Its v1
  * ids are held to a vector that is pinned in the test tree (`server/src/test/pinned/embedding-change/v1-ids.json`),
  * made once for invented values by an implementation apart from the script: the SQL of the retirement of model
  * identity v1 at the tag `legacy-retirement-tooling`, in the statement beside the vector (`v1-ids.sql`). No tool
  * makes the vector again; this suite reads it and compares. */
final class EmbeddingProfileIdsTest extends munit.FunSuite {
  private val script=Path.of("scripts","embedding-profile-ids.py")
  private final case class Ran(status: Int,out: String,err: String) {
    /** The four ids, by the names of their lines. */
    def ids: Map[String,String] = { assertEquals(status,0,err); out.linesIterator.map { case s"$name $id" => name->id }.toMap }
    def refused(using munit.Location): Unit = { assertEquals((status,out),(2,""),err); assert(err.startsWith("embedding-profile-ids: refused: "),err) }
  }
  private def run(arguments: List[(String,String)]): Ran = ran(arguments.map((name,value) => s"--$name=$value"))
  /** The script with `arguments` as they are. */
  private def ran(arguments: List[String]): Ran = {
    val command=List("python3",script.toString)++arguments
    val (out,err)=(Files.createTempFile("profile-ids-",".out"),Files.createTempFile("profile-ids-",".err"))
    try {
      val process=new ProcessBuilder(command.asJava).redirectInput(ProcessBuilder.Redirect.from(new java.io.File("/dev/null"))).redirectOutput(out.toFile).redirectError(err.toFile).start()
      assert(process.waitFor(60,TimeUnit.SECONDS),"the script did not end")
      Ran(process.exitValue,Files.readString(out),Files.readString(err))
    } finally { Files.deleteIfExists(out); Files.deleteIfExists(err) }
  }
  /** The members of the registry rows of a configuration's profile and of its embedding space, as the script takes
    * them. */
  private def members(config: Config): List[(String,String)] = {
    val (embedding,annotation)=(config.embedding,config.annotation)
    List("embedding-model"->embedding.model,"embedding-revision"->embedding.revision,"dimensions"->embedding.dimensions.toString,"send-dimensions"->embedding.sendDimensions.toString,
      "query-prefix"->embedding.queryPrefix,"document-prefix"->embedding.documentPrefix,"annotation-model"->annotation.model,"annotation-revision"->annotation.revision,
      "request-policy"->annotation.requestPolicy.identity,"response-bound"->annotation.maxResponseBytes.toString,"passage-identity"->ProblemPassages.identity)
  }
  private def addresses(embedding: String,annotation: String): List[(String,String)] = List("embedding-endpoint"->embedding,"annotation-endpoint"->annotation)
  /** Invented values, distinct wherever two members could be swapped: the two addresses, the two models, the two
    * revisions, the two prefixes, the dimensions and the response bound. They are the values of `v1-ids.sql`. */
  private val invented=List("embedding-model"->"embedding-model-one","embedding-revision"->"embedding-revision-one","dimensions"->"1536","send-dimensions"->"true",
    "query-prefix"->"query: ","document-prefix"->"passage: ","annotation-model"->"annotation-model-two","annotation-revision"->"annotation-revision-two",
    "request-policy"->"strict-json-schema:responseTokens2048","response-bound"->"65536","passage-identity"->"problem-context-coverage-v1:invented-passage-identity")
  private val inventedAddresses=addresses("https://embeddings.invalid/v1/embeddings","https://annotations.invalid/v1/chat/completions")
  private def pinned: Map[String,String] =
    Wire.parse(Files.readString(Path.of("server/src/test/pinned/embedding-change/v1-ids.json"))).as[Map[String,String]].fold(error => fail(error.toString),identity)

  test("CC.N14: the v2 ids that the script prints for the members of a configuration are the ids of that configuration's profile and embedding space in the server's catalog") {
    val base=Fixtures.config()
    val prefixed=base.copy(embedding=base.embedding.copy(revision="another revision, with spaces",dimensions=7,sendDimensions= !base.embedding.sendDimensions,queryPrefix="query: ",documentPrefix="passage (v2) | "),
      annotation=base.annotation.copy(model="another/annotation-model:8bit",revision="r~1"))
    List(base,prefixed).foreach { config =>
      val ids=run(members(config)++addresses(config.embedding.endpoint,config.annotation.endpoint)).ids
      assertEquals(ids.keySet,Set("v1-space","v1-profile","v2-space","v2-profile"))
      assertEquals((ids("v2-space"),ids("v2-profile")),(EmbeddingSpaceDescriptor.from(config.embedding).id,IndexProfileCatalog.current(config).preferred.profile))
      assert(ids.values.forall(_.matches("[0-9a-f]{64}")) && ids.values.toSet.size==4,ids.toString)
    }
  }

  test("CC.N14: the v1 ids that the script prints for the invented values, with both addresses given as addresses, are the pinned vector's, which the retirement's SQL made; and they are the same with the vector's hash of the embedding endpoint given in the place of that address") {
    val vector=pinned
    assertEquals(vector.keySet,Set("embeddingEndpointHash","v1Space","v1Profile"))
    val byAddress=run(invented++inventedAddresses).ids
    assertEquals((byAddress("v1-space"),byAddress("v1-profile")),(vector("v1Space"),vector("v1Profile")))
    val byHash=run(invented++List("embedding-endpoint-hash"->vector("embeddingEndpointHash"),inventedAddresses(1))).ids
    assertEquals(byHash,byAddress,"the hash of an address in the address's place gives the same four ids")
  }

  test("CC.N14: the script refuses a member with a quote, a backslash or a character outside U+0020 to U+007E, an address that is empty or has a space, a hash that is not 64 lower-case hexadecimal digits, dimensions that are no integer, a sendDimensions that is no boolean, and an endpoint given twice or not at all; it prints no id then") {
    def changed(name: String,value: String): List[(String,String)] = invented.map((member,stated) => member->(if(member==name) value else stated))
    assert(run(invented++inventedAddresses).status==0)
    for(name <- List("embedding-model","embedding-revision","query-prefix","document-prefix","annotation-model","annotation-revision","request-policy","response-bound","passage-identity");
        value <- List("with a \"quote","with a \\ backslash","with a tab\there","with a line\nend","with DEL \u007f","with \u00e8","with \u4e2d"))
      run(changed(name,value)++inventedAddresses).refused
    val hash="3c3d1f0068551cdf31788da73cc8986d01904e9d95f9e1fedbd5e263a52ff05c"
    for(address <- List("","https://embeddings.invalid/v1 /embeddings","https://embeddings.invalid/v1/embeddings\n","https://embeddings.invalid/\u00e8")) {
      run(invented++addresses(address,inventedAddresses(1)._2)).refused
      run(invented++addresses(inventedAddresses(0)._2,address)).refused
    }
    for(digits <- List(hash.dropRight(1),hash+"0",hash.toUpperCase,"g"+hash.drop(1),"")) {
      run(invented++List("embedding-endpoint-hash"->digits,inventedAddresses(1))).refused
      run(invented++List(inventedAddresses(0),"annotation-endpoint-hash"->digits)).refused
    }
    List("3.5","x","-3","","03").foreach(value => run(changed("dimensions",value)++inventedAddresses).refused)
    List("yes","True","1","").foreach(value => run(changed("send-dimensions",value)++inventedAddresses).refused)
    run(invented++inventedAddresses:+("embedding-endpoint-hash"->hash)).refused
    run(invented++List(inventedAddresses(1))).refused
  }

  test("the script never writes an option's value (the specification's amendment E14): an argument that is no option of the script is refused with its place alone, and an option of the script without a value or given twice with its name; an address that it is given is in neither output, however its option is mistyped") {
    // An address with what an address can hold: a credential, and a `=` of its own.
    val address="https://user:secret@annotation.invalid/v1/chat/completions?key=value"
    val members=invented.map((name,value) => s"--$name=$value"):+s"--embedding-endpoint=${inventedAddresses(0)._2}"
    def refusal(arguments: List[String],told: String)(using munit.Location): Unit = {
      val of=ran(arguments)
      List("secret","annotation.invalid","key=value").foreach(part => assert(!of.err.contains(part) && !of.out.contains(part),s"the address is in an output: ${of.err}${of.out}"))
      assertEquals((of.status,of.out,of.err),(2,"",s"embedding-profile-ids: refused: $told\n"))
    }
    val last=s"argument ${members.size+1}: no option of this script"
    // The review's input: the option of the annotation endpoint misspelt, with its address.
    refusal(members:+s"--annotation-endpoin=$address",last)
    refusal(members++List("--annotation-endpoin",address),last)
    // A colon where the `=` belongs: the text before the first `=` holds the address.
    refusal(members:+s"--annotation-endpoint:$address",last)
    refusal(members:+address,last)
    refusal(members++List("--annotation-endpoint"),"--annotation-endpoint: no value")
    refusal(List("--annotation-endpoint",s"--embedding-model=$address")++members,"--annotation-endpoint: no value")
    refusal(members++List(s"--annotation-endpoint=$address",s"--annotation-endpoint=$address"),"--annotation-endpoint: given twice")
    refusal(members.filterNot(member => member.startsWith("--dimensions=") || member.startsWith("--passage-identity="))++List("--annotation-endpoint",address),"missing: --dimensions, --passage-identity")
    // The same members with the option spelt right, in both forms of an option.
    assertEquals(ran(members++List("--annotation-endpoint",inventedAddresses(1)._2)).ids,run(invented++inventedAddresses).ids)
  }

  test("an argument that is no option of the script is refused by its place alone, with none of its own characters (the specification's amendment E14, as made exact after the last check of the build): what begins such an argument can be the beginning of an address, so the token `corp-host` of `--corp-host.example:8000/v1`, of `--corp-host` and of `--embedding-endpiont=http://corp-host.example:8000/v1` is in no line that the script writes") {
    // No word of the script: no option's name, no refusal and no line of the usage holds it.
    val token="corp-host"
    assert(!Files.readString(script).contains(token),"the token is a word of the script")
    val members=invented.map((name,value) => s"--$name=$value"):+s"--annotation-endpoint=${inventedAddresses(1)._2}"
    // An address in an option's place; letters and hyphens alone, as an option's name has them; and an address after
    // a mistyped name of an option, which was refused without the token before this case was written (the control).
    // Each at a place of its own among the arguments: the first, one in the middle, the last.
    val probes=List("--corp-host.example:8000/v1"->0,"--corp-host"->5,"--embedding-endpiont=http://corp-host.example:8000/v1"->members.size)
    val told=probes.map { (probe,before) => (probe,before+1,ran(members.take(before)++List(probe)++members.drop(before))) }
    assertEquals(told.collect { case (probe,_,of) if of.err.contains(token) || of.out.contains(token) => probe->(of.err+of.out).trim },Nil,"an argument that is no option, and what the script wrote with its token")
    told.foreach { (probe,place,of) => assertEquals((of.status,of.out,of.err),(2,"",s"embedding-profile-ids: refused: argument $place: no option of this script\n"),probe) }
  }
}
