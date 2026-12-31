import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {Applicability, Applicability_JsonCodec, Applicability_UEBACodec} from './Applicability.js'
import {Ref, Ref_JsonCodec, Ref_UEBACodec} from './Ref.js'
import {Standing, Standing_JsonCodec, Standing_UEBACodec} from './Standing.js'

export class SearchHit implements BaboonGeneratedLatest {
    private readonly _ref: Ref;
    private readonly _kind: string;
    private readonly _text: string;
    private readonly _standing: Standing;
    private readonly _applicability: Applicability;

    constructor(ref: Ref, kind: string, text: string, standing: Standing, applicability: Applicability) {
        this._ref = ref
        this._kind = kind
        this._text = text
        this._standing = standing
        this._applicability = applicability
    }

    public get ref(): Ref {
        return this._ref;
    }
    public get kind(): string {
        return this._kind;
    }
    public get text(): string {
        return this._text;
    }
    public get standing(): Standing {
        return this._standing;
    }
    public get applicability(): Applicability {
        return this._applicability;
    }

    public toJSON(): Record<string, unknown> {
        return {
            ref: this._ref,
            kind: this._kind,
            text: this._text,
            standing: this._standing,
            applicability: this._applicability
        };
    }

    public with(overrides: {ref?: Ref; kind?: string; text?: string; standing?: Standing; applicability?: Applicability}): SearchHit {
        return new SearchHit(
            'ref' in overrides ? overrides.ref! : this._ref,
            'kind' in overrides ? overrides.kind! : this._kind,
            'text' in overrides ? overrides.text! : this._text,
            'standing' in overrides ? overrides.standing! : this._standing,
            'applicability' in overrides ? overrides.applicability! : this._applicability
        );
    }

    public static fromPlain(obj: {ref: Ref; kind: string; text: string; standing: Standing; applicability: Applicability}): SearchHit {
        return new SearchHit(
            obj.ref,
            obj.kind,
            obj.text,
            obj.standing,
            obj.applicability
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return SearchHit.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return SearchHit.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#SearchHit'
    public baboonTypeIdentifier() {
        return SearchHit.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return SearchHit.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return SearchHit.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return SearchHit.BaboonMinReaderVersions
    }
    public static jsonCodec(): SearchHit_JsonCodec {
        return SearchHit_JsonCodec.instance
    }
    public static binCodec(): SearchHit_UEBACodec {
        return SearchHit_UEBACodec.instance
    }
}

export class SearchHit_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: SearchHit): unknown {
        if (this !== SearchHit_JsonCodec.lazyInstance.value) {
          return SearchHit_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "ref": Ref_JsonCodec.instance.encode(BaboonCodecContext.Default, value.ref),
            "kind": value.kind,
            "text": value.text,
            "standing": Standing_JsonCodec.instance.encode(BaboonCodecContext.Default, value.standing),
            "applicability": Applicability_JsonCodec.instance.encode(BaboonCodecContext.Default, value.applicability),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): SearchHit {
        if (this !== SearchHit_JsonCodec .lazyInstance.value) {
            return SearchHit_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new SearchHit (
            Ref_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["ref"]),
            obj["kind"] as string,
            obj["text"] as string,
            Standing_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["standing"]),
            Applicability_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["applicability"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return SearchHit_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return SearchHit_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#SearchHit'
    public baboonTypeIdentifier() {
        return SearchHit_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SearchHit_JsonCodec())
    public static get instance(): SearchHit_JsonCodec {
        return SearchHit_JsonCodec.lazyInstance.value
    }
}

export class SearchHit_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: SearchHit, writer: BaboonBinWriter): void {
        if (this !== SearchHit_UEBACodec.lazyInstance.value) {
            SearchHit_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                Ref_UEBACodec.instance.encode(ctx, value.ref, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 21)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.kind);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.text);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                Standing_UEBACodec.instance.encode(ctx, value.standing, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                Applicability_UEBACodec.instance.encode(ctx, value.applicability, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            Ref_UEBACodec.instance.encode(ctx, value.ref, writer);
            BinTools.writeString(writer, value.kind);
            BinTools.writeString(writer, value.text);
            Standing_UEBACodec.instance.encode(ctx, value.standing, writer);
            Applicability_UEBACodec.instance.encode(ctx, value.applicability, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): SearchHit {
        if (this !== SearchHit_UEBACodec .lazyInstance.value) {
            return SearchHit_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 3);
        if (ctx.useIndices && indexCount !== 3) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const ref = Ref_UEBACodec.instance.decode(ctx, reader);
        const kind = BinTools.readString(reader);
        const text = BinTools.readString(reader);
        const standing = Standing_UEBACodec.instance.decode(ctx, reader);
        const applicability = Applicability_UEBACodec.instance.decode(ctx, reader);
        return new SearchHit(
            ref,
            kind,
            text,
            standing,
            applicability,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return SearchHit_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return SearchHit_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#SearchHit'
    public baboonTypeIdentifier() {
        return SearchHit_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SearchHit_UEBACodec())
    public static get instance(): SearchHit_UEBACodec {
        return SearchHit_UEBACodec.lazyInstance.value
    }
}