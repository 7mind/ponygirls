import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {Applicability, Applicability_JsonCodec, Applicability_UEBACodec} from './Applicability.js'
import {Content, Content_JsonCodec, Content_UEBACodec} from './Content.js'
import {Provenance, Provenance_JsonCodec, Provenance_UEBACodec} from './Provenance.js'
import {Ref, Ref_JsonCodec, Ref_UEBACodec} from './Ref.js'
import {Standing, Standing_JsonCodec, Standing_UEBACodec} from './Standing.js'

export class Definition implements BaboonGeneratedLatest {
    private readonly _ref: Ref;
    private readonly _scope: string;
    private readonly _applicability: Applicability;
    private readonly _content: Content;
    private readonly _standing: Standing;
    private readonly _basis: Array<Ref>;
    private readonly _changeReason: string | undefined;
    private readonly _provenance: Provenance;

    constructor(ref: Ref, scope: string, applicability: Applicability, content: Content, standing: Standing, basis: Array<Ref>, changeReason: string | undefined, provenance: Provenance) {
        this._ref = ref
        this._scope = scope
        this._applicability = applicability
        this._content = content
        this._standing = standing
        this._basis = basis
        this._changeReason = changeReason
        this._provenance = provenance
    }

    public get ref(): Ref {
        return this._ref;
    }
    public get scope(): string {
        return this._scope;
    }
    public get applicability(): Applicability {
        return this._applicability;
    }
    public get content(): Content {
        return this._content;
    }
    public get standing(): Standing {
        return this._standing;
    }
    public get basis(): Array<Ref> {
        return this._basis;
    }
    public get changeReason(): string | undefined {
        return this._changeReason;
    }
    public get provenance(): Provenance {
        return this._provenance;
    }

    public toJSON(): Record<string, unknown> {
        return {
            ref: this._ref,
            scope: this._scope,
            applicability: this._applicability,
            content: this._content,
            standing: this._standing,
            basis: this._basis,
            changeReason: this._changeReason !== undefined ? this._changeReason : undefined,
            provenance: this._provenance
        };
    }

    public with(overrides: {ref?: Ref; scope?: string; applicability?: Applicability; content?: Content; standing?: Standing; basis?: Array<Ref>; changeReason?: string | undefined; provenance?: Provenance}): Definition {
        return new Definition(
            'ref' in overrides ? overrides.ref! : this._ref,
            'scope' in overrides ? overrides.scope! : this._scope,
            'applicability' in overrides ? overrides.applicability! : this._applicability,
            'content' in overrides ? overrides.content! : this._content,
            'standing' in overrides ? overrides.standing! : this._standing,
            'basis' in overrides ? overrides.basis! : this._basis,
            'changeReason' in overrides ? overrides.changeReason! : this._changeReason,
            'provenance' in overrides ? overrides.provenance! : this._provenance
        );
    }

    public static fromPlain(obj: {ref: Ref; scope: string; applicability: Applicability; content: Content; standing: Standing; basis: Array<Ref>; changeReason: string | undefined; provenance: Provenance}): Definition {
        return new Definition(
            obj.ref,
            obj.scope,
            obj.applicability,
            obj.content,
            obj.standing,
            obj.basis,
            obj.changeReason,
            obj.provenance
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Definition.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return Definition.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#Definition'
    public baboonTypeIdentifier() {
        return Definition.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return Definition.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return Definition.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return Definition.BaboonMinReaderVersions
    }
    public static jsonCodec(): Definition_JsonCodec {
        return Definition_JsonCodec.instance
    }
    public static binCodec(): Definition_UEBACodec {
        return Definition_UEBACodec.instance
    }
}

export class Definition_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Definition): unknown {
        if (this !== Definition_JsonCodec.lazyInstance.value) {
          return Definition_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "ref": Ref_JsonCodec.instance.encode(BaboonCodecContext.Default, value.ref),
            "scope": value.scope,
            "applicability": Applicability_JsonCodec.instance.encode(BaboonCodecContext.Default, value.applicability),
            "content": Content_JsonCodec.instance.encode(BaboonCodecContext.Default, value.content),
            "standing": Standing_JsonCodec.instance.encode(BaboonCodecContext.Default, value.standing),
            "basis": Array.from(value.basis).map(item => Ref_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "changeReason": value.changeReason === undefined ? null : value.changeReason,
            "provenance": Provenance_JsonCodec.instance.encode(BaboonCodecContext.Default, value.provenance),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Definition {
        if (this !== Definition_JsonCodec .lazyInstance.value) {
            return Definition_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Definition (
            Ref_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["ref"]),
            obj["scope"] as string,
            Applicability_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["applicability"]),
            Content_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["content"]),
            Standing_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["standing"]),
            (obj["basis"] as unknown[]).map(item => Ref_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            obj["changeReason"] === undefined || obj["changeReason"] === null ? undefined : obj["changeReason"] === undefined || obj["changeReason"] === null ? undefined : obj["changeReason"] as string,
            Provenance_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["provenance"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Definition_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return Definition_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#Definition'
    public baboonTypeIdentifier() {
        return Definition_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Definition_JsonCodec())
    public static get instance(): Definition_JsonCodec {
        return Definition_JsonCodec.lazyInstance.value
    }
}

export class Definition_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Definition, writer: BaboonBinWriter): void {
        if (this !== Definition_UEBACodec.lazyInstance.value) {
            Definition_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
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
                BinTools.writeString(buffer, value.scope);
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
                Applicability_UEBACodec.instance.encode(ctx, value.applicability, buffer);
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
                Content_UEBACodec.instance.encode(ctx, value.content, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 2)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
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
                BinTools.writeI32(buffer, Array.from(value.basis).length);
            for (const item of value.basis) {
                Ref_UEBACodec.instance.encode(ctx, item, buffer);
            }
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
                if (value.changeReason === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.changeReason);
            }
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
                Provenance_UEBACodec.instance.encode(ctx, value.provenance, buffer);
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
            BinTools.writeString(writer, value.scope);
            Applicability_UEBACodec.instance.encode(ctx, value.applicability, writer);
            Content_UEBACodec.instance.encode(ctx, value.content, writer);
            Standing_UEBACodec.instance.encode(ctx, value.standing, writer);
            BinTools.writeI32(writer, Array.from(value.basis).length);
            for (const item of value.basis) {
                Ref_UEBACodec.instance.encode(ctx, item, writer);
            }
            if (value.changeReason === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.changeReason);
            }
            Provenance_UEBACodec.instance.encode(ctx, value.provenance, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Definition {
        if (this !== Definition_UEBACodec .lazyInstance.value) {
            return Definition_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 6);
        if (ctx.useIndices && indexCount !== 6) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const ref = Ref_UEBACodec.instance.decode(ctx, reader);
        const scope = BinTools.readString(reader);
        const applicability = Applicability_UEBACodec.instance.decode(ctx, reader);
        const content = Content_UEBACodec.instance.decode(ctx, reader);
        const standing = Standing_UEBACodec.instance.decode(ctx, reader);
        const basis = Array.from({ length: BinTools.readCount(reader) }, () => Ref_UEBACodec.instance.decode(ctx, reader));
        const changeReason = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const provenance = Provenance_UEBACodec.instance.decode(ctx, reader);
        return new Definition(
            ref,
            scope,
            applicability,
            content,
            standing,
            basis,
            changeReason,
            provenance,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Definition_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return Definition_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#Definition'
    public baboonTypeIdentifier() {
        return Definition_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Definition_UEBACodec())
    public static get instance(): Definition_UEBACodec {
        return Definition_UEBACodec.lazyInstance.value
    }
}